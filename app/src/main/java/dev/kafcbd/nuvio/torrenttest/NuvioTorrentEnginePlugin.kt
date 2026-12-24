package dev.kafcbd.nuvio.torrenttest

import android.content.Context
import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.metaproviders.TmdbProvider
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.getQualityFromString
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioStream
import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import dev.kafcbd.nuvio.torrenttest.tv.TorrentPreflight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.suspendCoroutine

private const val TAG = "DiabloTorrentNuvio"
private const val API_BASE = "https://tv-git-feature-diablotorrent-api-kd-ef8e.vercel.app/api/diablotorrent"
private val API_KEY: String by lazy {
    val encoded = "EzE9dxRrMw4+LztiLQgxDzI5KigiHz5oHQkpFzNuNxEROAINKBAtIDcNMwoJGTURDj4QFSIdLWgtaQ8xA280Iw=="
    val scrambled = Base64.decode(encoded, Base64.DEFAULT)
    String(scrambled.map { (it.toInt() xor 0x5A).toByte() }.toByteArray(), StandardCharsets.UTF_8)
}
private const val MAX_TORRENT_BYTES = 4 * 1024 * 1024
private const val MAX_SEARCH_BYTES = 4 * 1024 * 1024
private const val MAX_RESULTS = 25
private const val VIDEO_EXTENSIONS = ".mkv,.mp4,.m4v,.avi,.webm,.mov,.ts,.m2ts"

@CloudstreamPlugin
class NuvioTorrentEnginePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DiabloTorrentApi())
        EngineHolder.setContext(context.applicationContext)
        Log.i(TAG, "DiabloTorrent provider loaded; native engine startup deferred")
    }
}

/**
 * Build NuvioEngineConfig against both supported host ABIs.
 * Engine 0.1.6 predates storageMode/memoryStorageCapacityBytes; 0.1.9
 * adds those fields. Invoke the Kotlin synthetic default constructor so
 * omitted settings retain each host version's own defaults.
 */
private fun createEngineConfigCompat(dataDir: File, cacheDir: File): NuvioEngineConfig {
    val configClass = NuvioEngineConfig::class.java
    val constructor = configClass.declaredConstructors.singleOrNull { candidate ->
        val types = candidate.parameterTypes
        types.size in 13..15 &&
            types.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker" &&
            types.getOrNull(types.size - 2) == Int::class.javaPrimitiveType
    } ?: throw NoSuchMethodException("Unsupported NuvioEngineConfig constructor ABI")

    constructor.isAccessible = true
    val types = constructor.parameterTypes
    val hasStorageMode = types[5].name == "com.nuvio.engine.NuvioStorageMode"

    val arguments: Array<Any?> = if (hasStorageMode) {
        require(types.size == 15) { "Unexpected NuvioEngineConfig storage-mode constructor" }
        val storageModeClass = Class.forName("com.nuvio.engine.NuvioStorageMode")
        val diskMode = storageModeClass.getField("Disk").get(null)
        arrayOf(
            dataDir,
            cacheDir,
            16L * 1024L * 1024L,
            512L * 1024L * 1024L,
            NuvioTorrentProfile.Fast,
            diskMode,
            256L * 1024L * 1024L,
            0,
            NuvioUploadMode.Disabled,
            0L,
            600_000,
            0,
            null,
            (1 shl 9) or (1 shl 11) or (1 shl 12),
            null
        )
    } else {
        require(types.size == 13 && types[5] == Int::class.javaPrimitiveType) {
            "Unexpected legacy NuvioEngineConfig constructor"
        }
        arrayOf(
            dataDir,
            cacheDir,
            16L * 1024L * 1024L,
            512L * 1024L * 1024L,
            NuvioTorrentProfile.Fast,
            0,
            NuvioUploadMode.Disabled,
            0L,
            600_000,
            0,
            null,
            (1 shl 7) or (1 shl 9) or (1 shl 10),
            null
        )
    }

    return constructor.newInstance(*arguments) as NuvioEngineConfig
}

private object EngineHolder {
    @Volatile private var instance: NuvioEngine? = null
    @Volatile private var appContext: Context? = null

    fun setContext(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun initialize() {
        val context = appContext ?: error("Plugin context was not provided by the DEX loader")
        if (instance != null) return
        val root = File(context.filesDir, "nuvio-diablotorrent").apply { mkdirs() }
        val cache = File(context.cacheDir, "nuvio-diablotorrent").apply { mkdirs() }
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(cache, "cache").apply { mkdirs() }
        instance = NuvioEngine.create(
            createEngineConfigCompat(dataDir, cacheDir),
            Dispatchers.IO
        )
    }

    fun requireEngine(): NuvioEngine {
        instance?.let { return it }
        initialize()
        return instance ?: error("Native engine initialization completed without an engine instance")
    }
}


/**
 * Invoke the host-provided suspend bridge without statically linking its ABI.
 * Nuvio engine 0.1.6/0.1.7 use the 8-argument bridge; 0.1.9 adds
 * NuvioStreamMode and therefore exposes the 9-argument bridge.
 */
private suspend fun prepareStreamCompat(
    engine: NuvioEngine,
    torrentId: String,
    fileIndex: Int,
    filenameHint: String
): NuvioStream = suspendCoroutine { continuation ->
    try {
        val bridge = NuvioEngine::class.java.declaredMethods.singleOrNull { method ->
            method.name == "prepareStream\$default" &&
                Modifier.isStatic(method.modifiers) && method.parameterCount in 8..9
        } ?: throw NoSuchMethodException("Unsupported NuvioEngine prepareStream ABI")

        bridge.isAccessible = true
        val arguments: Array<Any?> = when (bridge.parameterCount) {
            8 -> arrayOf(
                engine, torrentId, fileIndex, filenameHint, 0L, continuation, 1 shl 3, null
            )
            9 -> arrayOf(
                engine, torrentId, fileIndex, filenameHint, 0L, null, continuation,
                (1 shl 3) or (1 shl 4), null
            )
            else -> throw NoSuchMethodException("Unsupported NuvioEngine prepareStream bridge arity")
        }

        val result = bridge.invoke(null, *arguments)
        if (result !== COROUTINE_SUSPENDED) {
            val stream = result as? NuvioStream
                ?: throw IllegalStateException("NuvioEngine prepareStream returned an unexpected value")
            continuation.resumeWith(Result.success(stream))
        }
    } catch (error: InvocationTargetException) {
        continuation.resumeWith(Result.failure(error.targetException))
    } catch (error: Throwable) {
        continuation.resumeWith(Result.failure(error))
    }
}
private data class DiabloResult(
    val title: String,
    val downloadPath: String,
    val detailsPath: String,
    val seeders: Int,
    val leechers: Int,
    val size: String,
    val nfoWidth: Int? = null,
    val nfoHeight: Int? = null,
    val nfoVideoMbps: Double? = null,
    val nfoOverallMbps: Double? = null,
    val nfoCodec: String? = null,
    val nfoAudioTracks: String? = null,
    val nfoSubtitleTracks: String? = null
) {
    fun mediaInfo(): MediaInfo? {
        if (nfoWidth == null && nfoHeight == null && nfoVideoMbps == null &&
            nfoOverallMbps == null && nfoCodec == null &&
            nfoAudioTracks == null && nfoSubtitleTracks == null) return null
        return MediaInfo(nfoWidth, nfoHeight, nfoVideoMbps, nfoOverallMbps, nfoCodec, nfoAudioTracks, nfoSubtitleTracks)
    }

    fun withMediaInfo(info: MediaInfo?): DiabloResult = copy(
        nfoWidth = info?.width,
        nfoHeight = info?.height,
        nfoVideoMbps = info?.videoBitrateMbps,
        nfoOverallMbps = info?.overallBitrateMbps,
        nfoCodec = info?.videoCodec,
        nfoAudioTracks = info?.audioTracks,
        nfoSubtitleTracks = info?.subtitleTracks
    )

    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("downloadPath", downloadPath)
        .put("detailsPath", detailsPath)
        .put("seeders", seeders)
        .put("leechers", leechers)
        .put("size", size)
        .put("nfoWidth", nfoWidth ?: JSONObject.NULL)
        .put("nfoHeight", nfoHeight ?: JSONObject.NULL)
        .put("nfoVideoMbps", nfoVideoMbps ?: JSONObject.NULL)
        .put("nfoOverallMbps", nfoOverallMbps ?: JSONObject.NULL)
        .put("nfoCodec", nfoCodec ?: "")
        .put("nfoAudioTracks", nfoAudioTracks ?: "")
        .put("nfoSubtitleTracks", nfoSubtitleTracks ?: "")

    companion object {
        fun fromJson(json: JSONObject): DiabloResult {
            val path = json.getString("downloadPath")
            val details = json.optString("detailsPath")
            require(path.startsWith("/") && !path.startsWith("//")) { "Invalid tracker download path" }
            require(details.isBlank() || (details.startsWith("/") && !details.startsWith("//"))) {
                "Invalid tracker details path"
            }
            return DiabloResult(
                title = json.getString("title"),
                downloadPath = path,
                detailsPath = details,
                seeders = json.optInt("seeders"),
                leechers = json.optInt("leechers"),
                size = json.optString("size"),
                nfoWidth = json.optInt("nfoWidth").takeIf { json.has("nfoWidth") && !json.isNull("nfoWidth") && it > 0 },
                nfoHeight = json.optInt("nfoHeight").takeIf { json.has("nfoHeight") && !json.isNull("nfoHeight") && it > 0 },
                nfoVideoMbps = json.optDouble("nfoVideoMbps").takeIf { json.has("nfoVideoMbps") && !json.isNull("nfoVideoMbps") },
                nfoOverallMbps = json.optDouble("nfoOverallMbps").takeIf { json.has("nfoOverallMbps") && !json.isNull("nfoOverallMbps") },
                nfoCodec = json.optString("nfoCodec").takeIf { it.isNotBlank() },
                nfoAudioTracks = json.optString("nfoAudioTracks").takeIf { it.isNotBlank() },
                nfoSubtitleTracks = json.optString("nfoSubtitleTracks").takeIf { it.isNotBlank() }
            )
        }
    }
}

private data class DiabloBundle(
    val queryTitle: String,
    val series: Boolean,
    val results: List<DiabloResult>
) {
    fun encode(): String {
        val json = JSONObject()
            .put("queryTitle", queryTitle)
            .put("series", series)
            .put("results", JSONArray().apply { results.forEach { put(it.toJson()) } })
        val encoded = Base64.encodeToString(
            json.toString().toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "diablo-bundle://$encoded"
    }

    companion object {
        fun decode(value: String): DiabloBundle {
            if (value.startsWith("diablo://")) {
                val encoded = value.removePrefix("diablo://").substringBefore('?')
                val legacy = JSONObject(String(Base64.decode(encoded, Base64.URL_SAFE), StandardCharsets.UTF_8))
                return DiabloBundle(
                    queryTitle = legacy.optString("title"),
                    series = false,
                    results = listOf(DiabloResult.fromJson(legacy))
                )
            }
            require(value.startsWith("diablo-bundle://")) { "Invalid DiabloTorrent bundle URL" }
            val encoded = value.removePrefix("diablo-bundle://").substringBefore('?')
            val json = JSONObject(String(Base64.decode(encoded, Base64.URL_SAFE), StandardCharsets.UTF_8))
            val rows = json.optJSONArray("results") ?: JSONArray()
            val results = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(DiabloResult::fromJson) }
            require(results.isNotEmpty()) { "DiabloTorrent bundle is empty" }
            return DiabloBundle(json.optString("queryTitle"), json.optBoolean("series"), results)
        }
    }
}

private data class EpisodeCandidate(
    val result: DiabloResult,
    val filePath: String,
    val quality: String?
) {
    fun toJson(): JSONObject = JSONObject()
        .put("result", result.toJson())
        .put("filePath", filePath)
        .put("quality", quality ?: "")

    companion object {
        fun fromJson(json: JSONObject): EpisodeCandidate {
            val file = json.getString("filePath")
            require(file.isNotBlank() && !file.startsWith("/") && !file.split('/').contains("..")) {
                "Invalid torrent file path"
            }
            return EpisodeCandidate(
                result = DiabloResult.fromJson(json.getJSONObject("result")),
                filePath = file,
                quality = json.optString("quality").takeIf { it.isNotBlank() }
            )
        }
    }
}

private data class EpisodeSelection(
    val candidates: List<EpisodeCandidate>,
    val title: String,
    val season: Int,
    val episode: Int
) {
    fun encode(): String {
        val json = JSONObject()
            .put("title", title)
            .put("season", season)
            .put("episode", episode)
            .put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
        return "diablo-episode://" + Base64.encodeToString(
            json.toString().toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    companion object {
        fun decode(value: String): EpisodeSelection {
            require(value.startsWith("diablo-episode://")) { "Invalid DiabloTorrent episode selection" }
            val encoded = value.removePrefix("diablo-episode://")
            val json = JSONObject(String(Base64.decode(encoded, Base64.URL_SAFE), StandardCharsets.UTF_8))
            val rows = json.optJSONArray("candidates") ?: JSONArray()
            val candidates = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(EpisodeCandidate::fromJson) }
            require(candidates.isNotEmpty()) { "Episode has no torrent candidates" }
            return EpisodeSelection(
                candidates = candidates,
                title = json.optString("title"),
                season = json.optInt("season", 1),
                episode = json.optInt("episode", 1)
            )
        }
    }
}

internal data class MediaInfo(
    val width: Int?,
    val height: Int?,
    val videoBitrateMbps: Double?,
    val overallBitrateMbps: Double?,
    val videoCodec: String?,
    val audioTracks: String? = null,
    val subtitleTracks: String? = null
) {
    val above1080p: Boolean get() = (width ?: 0) > 1920 || (height ?: 0) > 1080
    fun label(): String {
        val resolution = if (width != null && height != null) "${width}x${height}" else null
        val rate = videoBitrateMbps ?: overallBitrateMbps
        val rateText = rate?.let { String.format(java.util.Locale.US, "%.1f Mbps", it) }
        return listOfNotNull(resolution, rateText, videoCodec,
            audioTracks?.let { "Audio: $it" },
            subtitleTracks?.let { "Felirat: $it" }
        ).joinToString(" · ")
    }

    companion object {
        fun parse(nfo: String): MediaInfo? {
            if (nfo.isBlank()) return null

            // DiabloTorrent NFOs may be plain MediaInfo, custom Hungarian text,
            // ASCII-art framed releases, or BDInfo reports. Remove only framing
            // glyphs so the actual field values remain intact.
            val lines = nfo.replace("\r", "").lines().map { raw ->
                raw.replace(Regex("^[\\s█▓▒░▀▄│║╔╗╚╝╠╣╬╦╩═]+"), "")
                    .replace(Regex("[\\s█▓▒░▀▄│║╔╗╚╝╠╣╬╦╩═]+$"), "")
            }
            val lowerLines = lines.map { it.lowercase() }

            fun firstMatch(pattern: Regex, source: List<String> = lines): MatchResult? =
                source.firstNotNullOfOrNull { pattern.find(it) }

            fun parseRate(value: String, unit: String): Double? {
                val number = value.replace(" ", "").replace(",", ".").toDoubleOrNull() ?: return null
                return if (unit.lowercase().startsWith("k")) number / 1000.0 else number
            }

            fun normalizeCodec(raw: String?): String? {
                if (raw.isNullOrBlank()) return null
                val value = raw
                    .replace(Regex("\\s*\\[[^\\]]*\\]"), "")
                    .replace(Regex("\\s*\\+\\s*$"), "")
                    .trim()
                return when {
                    Regex("(?i)\\b(hevc|h\\.?265|x265)\\b").containsMatchIn(value) -> "HEVC"
                    Regex("(?i)\\b(vc-?1)\\b").containsMatchIn(value) -> "VC-1"
                    Regex("(?i)\\b(avc|h\\.?264|x264)\\b").containsMatchIn(value) -> "H.264"
                    Regex("(?i)\\b(av1)\\b").containsMatchIn(value) -> "AV1"
                    else -> value.take(40).ifBlank { null }
                }
            }

            val firstPlaylist = lowerLines.indexOfFirst { it.contains("playlist report") }
            val playlistLines = if (firstPlaylist >= 0) {
                val nextPlaylist = (firstPlaylist + 1 until lines.size)
                    .firstOrNull { lowerLines[it].contains("playlist report") } ?: lines.size
                lines.subList(firstPlaylist, nextPlaylist)
            } else emptyList()
            val playlistLower = playlistLines.map { it.lowercase() }

            // Prefer the first PLAYLIST REPORT and its first VIDEO stream, as BDInfo
            // can list several playlists and multiple video streams.
            val videoSectionStart = playlistLower.indexOfFirst { it.trim() == "video:" || it.trim().startsWith("video:") }
            val audioSectionStart = if (videoSectionStart >= 0) {
                (videoSectionStart + 1 until playlistLines.size)
                    .firstOrNull { playlistLower[it].trim().startsWith("audio:") } ?: playlistLines.size
            } else -1
            val bdVideoLines = if (videoSectionStart >= 0) {
                playlistLines.subList(videoSectionStart + 1, audioSectionStart)
            } else emptyList()
            val bdVideoRow = bdVideoLines.firstOrNull { line ->
                line.isNotBlank() &&
                    !line.contains("codec", true) &&
                    !line.trim().matches(Regex("[-= ]+")) &&
                    Regex("(?i)\\b(?:kbps|mbps)\\b").containsMatchIn(line)
            }

            val videoStart = lines.indexOfFirst { it.trim().equals("Video", true) || it.trim().startsWith("Video #", true) }
            val audioStart = if (videoStart >= 0) {
                (videoStart + 1 until lines.size).firstOrNull {
                    lines[it].trim().equals("Audio", true) || lines[it].trim().startsWith("Audio #", true)
                } ?: lines.size
            } else -1
            val mediaInfoVideoLines = if (videoStart >= 0) {
                lines.subList(videoStart, audioStart)
            } else lines

            val hungarianResolution = firstMatch(Regex("(?i)Felbontás\\s*[:.]\\s*([0-9][0-9 ]{2,})\\s*[x*×]\\s*([0-9][0-9 ]{2,})"))
            val dimensionMatch = firstMatch(Regex("(?i)\\b(\\d{3,4})\\s*[x*×]\\s*(\\d{3,4})\\b"))
            var width = hungarianResolution?.groupValues?.getOrNull(1)?.replace(" ", "")?.toIntOrNull()
                ?: dimensionMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            var height = hungarianResolution?.groupValues?.getOrNull(2)?.replace(" ", "")?.toIntOrNull()
                ?: dimensionMatch?.groupValues?.getOrNull(2)?.toIntOrNull()

            if (width == null || height == null) {
                val widthValue = firstMatch(Regex("(?i)\\bWidth\\s*:\\s*([0-9, ]+)"), mediaInfoVideoLines)
                    ?.groupValues?.getOrNull(1)?.replace(",", "")?.replace(" ", "")?.toIntOrNull()
                val heightValue = firstMatch(Regex("(?i)\\bHeight\\s*:\\s*([0-9, ]+)"), mediaInfoVideoLines)
                    ?.groupValues?.getOrNull(1)?.replace(",", "")?.replace(" ", "")?.toIntOrNull()
                width = width ?: widthValue
                height = height ?: heightValue
            }

            if (height == null) {
                val heightToken = firstMatch(Regex("(?i)\\b(2160|1440|1080|720|576|540|480|360)p\\b"))
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                height = heightToken
                width = width ?: when (heightToken) {
                    2160 -> 3840
                    1440 -> 2560
                    1080 -> 1920
                    720 -> 1280
                    576 -> 1024
                    540 -> 960
                    480 -> 854
                    360 -> 640
                    else -> null
                }
            }

            val explicitCodec = firstMatch(
                Regex("(?i)(?:Video[ ._-]*codec|Format|Codec ID)[ ._:-]*\\s*(.+)"),
                mediaInfoVideoLines
            )?.groupValues?.getOrNull(1)
            val bdCodec = bdVideoRow?.let {
                Regex("(?i)^\\s*\\*?\\s*(.+?)\\s+[0-9][0-9,.]*\\s*(?:kbps|mbps)\\b").find(it)
                    ?.groupValues?.getOrNull(1)?.replace(Regex("(?i)\\s+Video$"), "")
            }
            val fallbackCodec = firstMatch(Regex("(?i)\\b(HEVC|H\\.?265|x265|VC-1|AVC|H\\.?264|x264|AV1)\\b"))
                ?.groupValues?.getOrNull(1)
            val codec = normalizeCodec(explicitCodec ?: bdCodec ?: fallbackCodec)

            val videoFormatRateLine = firstMatch(
                Regex("(?i)^\\s*Video\\s+Format\\s*[:.]\\s*.*?~?\\s*([0-9][0-9 ,.]*?)\\s*(kbps|kbit/s|kb/s|mbps|mbit/s|mb/s)\\b")
            )
            val customRateLine = firstMatch(
                Regex("(?i)^(?:Video\\s*)?Bit\\s*rate[ ._:-]*\\s*([0-9][0-9 ,.]*?)\\s*(kbps|kbit/s|kb/s|mbps|mbit/s|mb/s)\\b"),
                mediaInfoVideoLines
            )
            val legacyRateLine = firstMatch(
                Regex("(?i)^Ennyi\\s+fem\\s+kellett\\s*[:.]\\s*([0-9][0-9 ,.]*?)\\s*(kbps|kbit/s|kb/s|mbps|mbit/s|mb/s)\\b")
            )
            val mediaInfoRateLine = firstMatch(
                Regex("(?i)\\bBit rate\\s*:\\s*([0-9][0-9 ,.]*?)\\s*(kb/s|kbit/s|mb/s|mbit/s)\\b"),
                mediaInfoVideoLines
            )
            val bdRateLine = bdVideoRow?.let {
                Regex("(?i)\\b([0-9][0-9,.]*)\\s*(kbps|mbps)\\b").find(it)
            }
            val videoRate = when {
                videoFormatRateLine != null -> parseRate(videoFormatRateLine.groupValues[1], videoFormatRateLine.groupValues[2])
                customRateLine != null -> parseRate(customRateLine.groupValues[1], customRateLine.groupValues[2])
                legacyRateLine != null -> parseRate(legacyRateLine.groupValues[1], legacyRateLine.groupValues[2])
                mediaInfoRateLine != null -> parseRate(mediaInfoRateLine.groupValues[1], mediaInfoRateLine.groupValues[2])
                bdRateLine != null -> parseRate(bdRateLine.groupValues[1], bdRateLine.groupValues[2])
                else -> null
            }

            val overallRateLine = firstMatch(
                Regex("(?i)(?:Total Bitrate|Overall bit rate)\\s*:\\s*([0-9][0-9 ,.]*?)\\s*(kbps|kbit/s|kb/s|mbps|mbit/s|mb/s)\\b"),
                playlistLines.ifEmpty { lines }
            )
            val overallRate = overallRateLine?.let {
                parseRate(it.groupValues[1], it.groupValues[2])
            }

            fun trackSummary(start: Regex, end: Regex): String? {
                val startIndex = lines.indexOfFirst { start.matches(it.trim()) }
                if (startIndex < 0) return null
                val endIndex = (startIndex + 1 until lines.size).firstOrNull { end.matches(lines[it].trim()) }
                    ?: lines.size
                val values = lines.subList(startIndex + 1, endIndex)
                    .map { it.trim() }
                    .filter { line ->
                        line.isNotBlank() && !line.matches(Regex("[-= ]+")) &&
                            (line.startsWith("*") ||
                                Regex("(?i)^(format|format\\s*/\\s*info|codec id|bit rate|bit rate mode|channel\\(s\\)|channel layout|sampling rate|language|title|compression mode|default|forced)\\s*:").containsMatchIn(line))
                    }
                    .distinct()
                    .take(10)
                return values.joinToString(" / ").take(220).ifBlank { null }
            }
            val audioTracks = trackSummary(
                Regex("(?i)^Audio(?:\\s+#\\d+)?\\s*:?$"),
                Regex("(?i)^(Text|Subtitle|Subtitles|Chapters?|Menu)(?:\\s+#?\\d+)?\\s*:?$")
            )
            val subtitleTracks = trackSummary(
                Regex("(?i)^(Text|Subtitle|Subtitles)(?:\\s+#\\d+)?\\s*:?$"),
                Regex("(?i)^(Chapters?|Menu|General)(?:\\s+#?\\d+)?\\s*:?$")
            )

            if (width == null && height == null && videoRate == null && overallRate == null &&
                codec == null && audioTracks == null && subtitleTracks == null) return null
            return MediaInfo(width, height, videoRate, overallRate, codec, audioTracks, subtitleTracks)
        }
    }
}

private data class EpisodeNumber(val season: Int, val episode: Int)

private class DiabloTorrentApi : TmdbProvider() {
    override var name = "DiabloTorrent"
    override var mainUrl = "https://diablotorrent.net"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val useMetaLoadResponse = true

    override suspend fun search(query: String): List<SearchResponse> = withContext(Dispatchers.IO) {
        val requestedSeries = query.startsWith("__series__:")
        val requestedMovie = query.startsWith("__movie__:")
        val rawQuery = query.removePrefix("__series__:").removePrefix("__movie__:").trim().take(200)
        val imdbId = Regex("(?i)\\btt\\d{5,12}\\b").find(rawQuery)?.value
        val keywords = rawQuery.replace(Regex("(?i)\\btt\\d{5,12}\\b"), "").trim().take(160)
        val displayTitle = keywords.ifBlank { imdbId ?: rawQuery }
        if (keywords.isBlank() && imdbId.isNullOrBlank()) {
            Log.w(TAG, "Search skipped: empty title and IMDb ID")
            return@withContext emptyList()
        }

        val searchUrl = buildString {
            append("$API_BASE?action=search")
            if (keywords.isNotBlank()) append("&q=").append(URLEncoder.encode(keywords, "UTF-8"))
            if (!imdbId.isNullOrBlank()) append("&imdb=").append(URLEncoder.encode(imdbId, "UTF-8"))
        }
        val safeEndpoint = runCatching {
            val parsed = URL(searchUrl)
            parsed.path + parsed.query?.let { "?$it" }.orEmpty()
        }.getOrDefault("/api/diablotorrent?action=search")

        try {
            Log.i(TAG, "Search request: GET $safeEndpoint; auth=Bearer [REDACTED]")
            val response = apiGetResponse(searchUrl, MAX_SEARCH_BYTES, "application/json")
            Log.i(TAG, "Search HTTP status: ${response.statusCode}; endpoint=$safeEndpoint")
            if (response.statusCode !in 200..299) {
                val errorJson = runCatching {
                    JSONObject(String(response.body, StandardCharsets.UTF_8))
                }.getOrNull()
                val serverMessage = errorJson?.optString("detail")?.takeIf { it.isNotBlank() }
                    ?: errorJson?.optString("error")?.takeIf { it.isNotBlank() }
                throw IllegalStateException(
                    "DiabloTorrent API HTTP ${response.statusCode}" +
                        (serverMessage?.let { ": ${it.take(180)}" } ?: "")
                )
            }

            val json = JSONObject(String(response.body, StandardCharsets.UTF_8))
            val rows = json.optJSONArray("results")
            val declaredCount = json.optInt("count", rows?.length() ?: 0)
            val rawCount = rows?.length() ?: 0
            Log.i(TAG, "Search JSON counts: declared=$declaredCount, resultsArray=$rawCount")

            if (rows == null) {
                throw IllegalStateException(
                    "DiabloTorrent API response is missing 'results' array (HTTP ${response.statusCode})"
                )
            }

            val results = ArrayList<DiabloResult>(minOf(rows.length(), MAX_RESULTS))
            var invalidRows = 0
            for (index in 0 until minOf(rows.length(), MAX_RESULTS)) {
                val row = rows.optJSONObject(index)
                if (row == null) {
                    invalidRows++
                    continue
                }
                val title = row.optString("title", "").trim()
                val path = row.optString("downloadPath", "")
                val details = row.optString("detailsPath", "")
                if (title.isBlank() || !path.startsWith("/") || path.startsWith("//")) {
                    invalidRows++
                    continue
                }
                // Do not reject a release solely because its filename contains a resolution token.
                // NFO MediaInfo is the authoritative source for the confirmed >1080p exclusion.
                results += DiabloResult(
                    title = title,
                    downloadPath = path,
                    detailsPath = details.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: "",
                    seeders = row.optInt("seeders", 0),
                    leechers = row.optInt("leechers", 0),
                    size = row.optString("size", "")
                )
            }
            Log.i(
                TAG,
                "Search rows before NFO: raw=$rawCount, parsed=${results.size}, invalid=$invalidRows, " +
                    "title-only-resolution-filtered=0 (filename-only filter disabled)"
            )

            // Inspect every parsed source's NFO before ranking; NFO metadata is retained for every result.
            val mediaInfoByPath = inspectMediaInfo(results)
            val enrichedResults = results.map { result ->
                result.withMediaInfo(mediaInfoByPath[result.detailsPath])
            }
            val confirmedAbove1080p = enrichedResults.count { it.mediaInfo()?.above1080p == true }
            val rankedResults = enrichedResults
                .filter { it.mediaInfo()?.above1080p != true }
                .sortedByDescending {
                    sourceScore(displayTitle, it, it.mediaInfo())
                }

            Log.i(
                TAG,
                "Search filtering: raw=$rawCount, parsed=${results.size}, " +
                    "confirmedAbove1080p=$confirmedAbove1080p, final=${rankedResults.size}"
            )

            val found = ArrayList<SearchResponse>(1)
            if (rankedResults.isNotEmpty()) {
                val inferredSeries = rankedResults.any { isSeriesRelease(it.title) } ||
                    rankedResults.any { result -> Regex("(?i)\\bS\\d{1,2}E\\d{1,3}\\b|\\b\\d{1,2}x\\d{1,3}\\b").containsMatchIn(result.title) }
                val asSeries = requestedSeries || (!requestedMovie && inferredSeries)
                if (asSeries) {
                    val seriesResults = rankedResults.filter { isSeriesRelease(it.title) || !inferredSeries }
                    val seriesBundle = DiabloBundle(displayTitle, true, seriesResults.ifEmpty { rankedResults })
                    found += newTvSeriesSearchResponse(
                        name = displayTitle,
                        url = seriesBundle.encode(),
                        type = TvType.TvSeries,
                        fix = false
                    ) {
                        this.year = year
                        this.quality = qualityFromRelease(rankedResults.first().title)
                    }
                } else {
                    val movieBundle = DiabloBundle(displayTitle, false, rankedResults)
                    found += newMovieSearchResponse(
                        name = displayTitle,
                        url = movieBundle.encode(),
                        type = TvType.Movie,
                        fix = false
                    ) {
                        this.quality = qualityFromRelease(rankedResults.first().title)
                    }
                }
            }

            Log.i(
                TAG,
                "Search complete: endpoint=$safeEndpoint; HTTP=${response.statusCode}; " +
                    "raw=$rawCount; parsed=${results.size}; final=${rankedResults.size}; responses=${found.size}"
            )
            found
        } catch (error: Exception) {
            val message = (error.message ?: error.javaClass.simpleName).take(240)
            Log.e(TAG, "Search failed: endpoint=$safeEndpoint; reason=$message", error)
            emptyList()
        }
    }

    override suspend fun load(url: String) = withContext(Dispatchers.IO) {
        if (!url.startsWith("diablo-bundle://") && !url.startsWith("diablo://") && !url.startsWith("diablo-episode://")) {
            return@withContext super.load(url)
        }
        if (url.startsWith("diablo-episode://")) {
            throw IllegalArgumentException("Select the series first, then open an episode")
        }
        val bundle = DiabloBundle.decode(url)
        if (!bundle.series) {
            return@withContext newMovieLoadResponse(
                name = bundle.queryTitle,
                url = url,
                type = TvType.Movie,
                dataUrl = url
            )
        }

        val grouped = linkedMapOf<Pair<Int, Int>, MutableList<EpisodeCandidate>>()
        val torrentBytesByPath = downloadTorrents(bundle.results)
        for (result in bundle.results) {
            try {
                val torrentBytes = torrentBytesByPath[result.downloadPath] ?: continue
                val preflight = TorrentPreflight.inspect(torrentBytes)
                val candidates = preflight.files.filter { file ->
                    isVideoFile(file.path) && !isAbove1080p(file.path) && !isSampleFile(file.path)
                }
                val releaseEpisode = parseEpisodeNumber(result.title)
                val seasonRange = parseSeasonRange(result.title)
                val releaseSeason = parseSeasonNumber(result.title)
                val looksLikeSeasonPack = candidates.size > 1 &&
                    (seasonRange != null || Regex("(?i)\\b(complete|full|season|series)\\b").containsMatchIn(result.title) || releaseSeason != null)
                if (releaseEpisode == null && releaseSeason == null && seasonRange == null && !looksLikeSeasonPack &&
                    candidates.none { parseEpisodeNumber(it.path) != null }) continue
                val seasonFallback = releaseSeason ?: releaseEpisode?.season ?: seasonRange?.first ?: 1
                candidates.forEachIndexed { index, file ->
                    val number = parseEpisodeNumber(file.path) ?: releaseEpisode ?: EpisodeNumber(seasonFallback, index + 1)
                    if (seasonRange != null && number.season !in seasonRange.first..seasonRange.last) return@forEachIndexed
                    val key = number.season to number.episode
                    grouped.getOrPut(key) { mutableListOf() } += EpisodeCandidate(
                        result = result,
                        filePath = file.path,
                        quality = qualityLabel(result.title + " " + file.path)
                    )
                }
            } catch (error: Exception) {
                Log.w(TAG, "Skipping unreadable series torrent: " + error.javaClass.simpleName)
            }
        }

        val episodes = grouped.entries.sortedWith(compareBy({ it.key.first }, { it.key.second })).map { entry ->
            val number = EpisodeNumber(entry.key.first, entry.key.second)
            val firstPath = entry.value.firstOrNull()?.filePath.orEmpty()
            val episodeTitle = episodeDisplayName(firstPath, number)
            val selection = EpisodeSelection(
                candidates = entry.value.distinctBy { it.result.downloadPath to it.filePath },
                title = episodeTitle,
                season = number.season,
                episode = number.episode
            )
            this@DiabloTorrentApi.newEpisode(selection.encode(), {
                name = episodeTitle
                season = number.season
                episode = number.episode
            }, false)
        }

        require(episodes.isNotEmpty()) {
            "No supported episode files were found in the DiabloTorrent results"
        }
        newTvSeriesLoadResponse(
            name = bundle.queryTitle,
            url = url,
            type = TvType.TvSeries,
            episodes = episodes
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        // Nuvio 1.2.0-beta.5 passes TmdbLink JSON to loadLinks for TmdbProvider
        // extensions. It contains IMDb/TMDB IDs and the exact requested episode.
        var episode: EpisodeSelection? = null
        val results: List<DiabloResult>
        if (data.startsWith("diablo-episode://")) {
            episode = EpisodeSelection.decode(data)
            results = episode!!.candidates.map { it.result }.distinctBy { it.downloadPath }
        } else if (data.startsWith("diablo-bundle://") || data.startsWith("diablo://")) {
            results = DiabloBundle.decode(data).results.distinctBy { it.downloadPath }
        } else {
            val metadata = runCatching { JSONObject(data) }.getOrNull()
                ?: throw IllegalArgumentException("Unsupported Nuvio loadLinks metadata")
            val imdbId = metadata.optString("imdbID").takeIf { Regex("(?i)^tt\\d{5,12}$").matches(it) }
            val title = metadata.optString("movieName").ifBlank { metadata.optString("title") }
            val season = metadata.optInt("season", -1).takeIf { it >= 0 }
            val requestedEpisode = metadata.optInt("episode", -1).takeIf { it >= 0 }
            val tmdbId = metadata.optString("tmdbID")
            Log.i(TAG, "TmdbLink metadata fields: movieName=" + title.take(120) + ", imdbID=" + (imdbId ?: "") +
                ", tmdbID=" + tmdbId.take(40) + ", season=" + season + ", episode=" + requestedEpisode)
            val isSeriesEpisode = season != null && requestedEpisode != null

            // IMDb lookup is primary for movies and series. Search by title only if
            // IMDb is missing or returns no usable result rows.
            var bundle = if (imdbId != null) resolveSearchBundle(imdbId, title, isSeriesEpisode) else null
            if (bundle == null && title.isNotBlank()) bundle = resolveSearchBundle(title, title, isSeriesEpisode)
            if (bundle == null || bundle.results.isEmpty()) {
                Log.w(TAG, "TMDB lookup produced no DiabloTorrent results; imdbPresent=${imdbId != null}")
                return@withContext false
            }

            if (isSeriesEpisode) {
                episode = resolveEpisodeSelection(title.ifBlank { bundle.queryTitle }, bundle.results, season!!, requestedEpisode!!)
                if (episode == null) {
                    Log.i(TAG, "No torrent files matched requested S%02dE%02d".format(season, requestedEpisode))
                    return@withContext false
                }
                results = episode!!.candidates.map { it.result }.distinctBy { it.downloadPath }
            } else {
                results = bundle.results.distinctBy { it.downloadPath }
            }
        }
        if (results.isEmpty()) return@withContext false

        // NFO metadata is embedded in the selected search bundle; do not fetch it again
        // during playback resolution. Keep each candidate isolated from other failures.
        val mediaInfo = results.mapNotNull { result ->
            result.mediaInfo()?.let { result.detailsPath to it }
        }.toMap()
        var published = 0

        for ((rankIndex, result) in results.withIndex()) {
            var stage = "torrent-download"
            try {
                val torrentBytes = downloadTorrent(result.downloadPath)
                stage = "torrent-preflight"
                val preflight = TorrentPreflight.inspect(torrentBytes)
                val trackerHost = URI(preflight.announceUrl).host?.lowercase()
                    ?: error("Private torrent has no valid tracker host")
                require(trackerHost == "diablotorrent.net" || trackerHost.endsWith(".diablotorrent.net")) {
                    "Rejected: torrent announce URL is not a DiabloTorrent tracker"
                }
                require(preflight.privateTorrent && preflight.trackerUrls.size == 1) {
                    "Rejected: torrent must be private and use one tracker URL"
                }

                val info = mediaInfo[result.detailsPath]
                if (info?.above1080p == true) {
                    Log.i(TAG, "Skipping NFO-confirmed video above 1080p")
                    continue
                }

                val engine = EngineHolder.requireEngine()
                stage = "engine-add"
                val torrentId = withTimeout(45_000) { engine.addTorrent(torrentBytes) }
                stage = "engine-file-list"
                val files = withTimeout(20_000) { engine.files(torrentId) }.filter { file ->
                    isVideoFile(file.path) && !isAbove1080p(file.path)
                }
                val video = if (episode != null) {
                    val exactPath = episode.candidates.firstOrNull {
                        it.result.downloadPath == result.downloadPath
                    }?.filePath
                    files.firstOrNull { it.path == exactPath }
                } else {
                    files.filterNot { file -> isSampleFile(file.path) }.maxByOrNull { it.size }
                        ?: files.maxByOrNull { it.size }
                } ?: continue

                stage = "stream-prepare"
                val stream = withTimeout(60_000) {
                    prepareStreamCompat(
                        engine = engine,
                        torrentId = torrentId,
                        fileIndex = video.index,
                        filenameHint = video.path.substringAfterLast('/')
                    )
                }
                val title = episode?.title ?: result.title
                val releaseQuality = qualityLabel(result.title + " " + video.path)
                val technical = info?.label()?.takeIf { it.isNotBlank() }
                val rate = info?.videoBitrateMbps ?: info?.overallBitrateMbps
                val networkNote = rate?.let {
                    if (it > 5.0) " · above 5 Mbps" else " · within 5 Mbps target"
                }.orEmpty()
                val metadata = listOfNotNull(
                    "Ajánlás #${rankIndex + 1}",
                    releaseQuality ?: if (info?.height != null) "${info.height}p" else null,
                    technical,
                    result.size.takeIf { it.isNotBlank() },
                    if (result.seeders > 0 || result.leechers > 0) "S ${result.seeders} · L ${result.leechers}" else null
                ).joinToString(" · ")
                val displayName = listOf(title, metadata).filter { it.isNotBlank() }.joinToString(" — ") + networkNote
                callback(
                    newExtractorLink(
                        source = name,
                        name = displayName.ifBlank { title + " — DiabloTorrent" },
                        url = stream.url
                    )
                )
                published++
            } catch (error: Exception) {
                Log.w(
                    TAG,
                    "Source ${rankIndex + 1} failed at $stage: ${error.javaClass.simpleName}: " +
                        (error.message ?: "no details").take(220)
                )
            }
        }

        Log.i(TAG, "Published ${published} manually selectable DiabloTorrent source(s)")
        published > 0
    }

    private suspend fun resolveSearchBundle(query: String, displayTitle: String, series: Boolean): DiabloBundle? {
        val hintedQuery = (if (series) "__series__:" else "__movie__:") + query
        Log.i(TAG, "DiabloTorrent query=" + query + ", series=" + series)
        val responses = runCatching { search(hintedQuery) }.getOrElse {
            Log.w(TAG, "IMDb/title search failed: ${it.javaClass.simpleName}")
            emptyList()
        }
        Log.i(TAG, "DiabloTorrent raw search rows=" + responses.size + " query=" + query)
        val response = responses.firstOrNull { if (series) it.type == TvType.TvSeries else it.type == TvType.Movie }
            ?: responses.firstOrNull()
            ?: return null
        return runCatching { DiabloBundle.decode(response.url).copy(queryTitle = displayTitle, series = series) }.getOrNull()
    }

    private suspend fun resolveEpisodeSelection(
        title: String,
        results: List<DiabloResult>,
        season: Int,
        episodeNumber: Int
    ): EpisodeSelection? {
        val torrentBytesByPath = downloadTorrents(results)
        val selected = mutableListOf<EpisodeCandidate>()
        for (result in results) {
            try {
                val bytes = torrentBytesByPath[result.downloadPath] ?: continue
                val files = TorrentPreflight.inspect(bytes).files
                    .filter { isVideoFile(it.path) && !isSampleFile(it.path) && !isAbove1080p(it.path) }
                    .sortedBy { it.path.lowercase() }
                if (files.isEmpty()) continue
                val releaseEpisode = parseEpisodeNumber(result.title)
                val releaseSeason = parseSeasonNumber(result.title)
                val seasonRange = parseSeasonRange(result.title)
                val isPack = releaseEpisode == null &&
                    (releaseSeason == season || seasonRange?.let { season in it.first..it.last } == true ||
                        Regex("(?i)\\b(complete|full|season|series)\\b").containsMatchIn(result.title))
                val exactFiles = files.filter { parseEpisodeNumber(it.path) == EpisodeNumber(season, episodeNumber) }
                when {
                    exactFiles.isNotEmpty() -> exactFiles.forEach { file ->
                        selected += EpisodeCandidate(result, file.path, qualityLabel(result.title + " " + file.path))
                    }
                    releaseEpisode == EpisodeNumber(season, episodeNumber) -> files.maxByOrNull { it.size }?.let { file ->
                        selected += EpisodeCandidate(result, file.path, qualityLabel(result.title + " " + file.path))
                    }
                    isPack -> {
                        // Last resort for season packs whose filenames contain no episode marker.
                        files.filter { parseEpisodeNumber(it.path) == null }.getOrNull(episodeNumber - 1)?.let { file ->
                            selected += EpisodeCandidate(result, file.path, qualityLabel(result.title + " " + file.path))
                        }
                    }
                }
            } catch (error: Exception) {
                Log.w(TAG, "Skipping unreadable episode candidate: ${error.javaClass.simpleName}")
            }
        }
        val distinct = selected.distinctBy { it.result.downloadPath to it.filePath }
        Log.i(TAG, "Episode filter S%02dE%02d raw=" .format(season, episodeNumber) + results.size + ", matched=" + distinct.size)
        return distinct.takeIf { it.isNotEmpty() }?.let { EpisodeSelection(it, title, season, episodeNumber) }
    }

    /**
     * Advisory 100-point source ranking: title match 25, resolution 20, bitrate 20,
     * seed availability 20, audio tags 10, and parsed NFO completeness 5.
     * It never chooses a source or removes 720p releases.
     */
    private fun sourceScore(query: String, result: DiabloResult, info: MediaInfo?): Int {
        val normalize = { value: String ->
            value.lowercase()
                .replace(Regex("[^a-z0-9áéíóöőúüű]+"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.length > 1 }
                .toSet()
        }
        val queryTokens = normalize(query)
        val titleTokens = normalize(result.title)
        val titleScore = if (queryTokens.isEmpty()) 0 else
            (25.0 * queryTokens.count { it in titleTokens } / queryTokens.size).toInt()

        val height = info?.height ?: when {
            Regex("(?i)\\b1080p\\b").containsMatchIn(result.title) -> 1080
            Regex("(?i)\\b720p\\b").containsMatchIn(result.title) -> 720
            Regex("(?i)\\b(576|540|480|360)p\\b").containsMatchIn(result.title) -> 480
            else -> null
        }
        val resolutionScore = when {
            height != null && height >= 1000 -> 20
            height != null && height >= 700 -> 16
            height != null -> 8
            else -> 7
        }

        val rawRate = info?.videoBitrateMbps ?: info?.overallBitrateMbps
        val bitrateScore = when {
            rawRate == null -> 5
            rawRate in 4.0..7.5 -> 20
            rawRate in 3.0..10.0 -> 17
            rawRate in 1.5..3.0 -> 12
            rawRate in 10.0..15.0 -> 12
            rawRate < 1.5 -> 5
            else -> 8
        }.let { if (info?.videoBitrateMbps == null && rawRate != null) (it * 0.75).toInt() else it }

        val seedScore = when {
            result.seeders >= 11 -> 20
            result.seeders >= 6 -> 17
            result.seeders >= 3 -> 13
            result.seeders == 2 -> 9
            result.seeders == 1 -> 6
            else -> 0
        }

        val lowerTitle = result.title.lowercase()
        val audioScore = when {
            Regex("(?i)\\b(atmos|truehd|dts.?hd|dts.?x|eac3|ddp|dd\\+|flac)\\b").containsMatchIn(lowerTitle) -> 10
            Regex("(?i)\\b(ac3|dd|dts|aac|opus)\\b").containsMatchIn(lowerTitle) -> 7
            else -> 4
        }
        val nfoScore = if (info != null) 5 else 0
        return titleScore + resolutionScore + bitrateScore + seedScore + audioScore + nfoScore
    }

    private fun downloadTorrent(path: String): ByteArray {
        require(path.startsWith("/") && !path.startsWith("//")) { "Invalid tracker download path" }
        val encodedPath = URLEncoder.encode(path, "UTF-8")
        return apiGet("$API_BASE?action=download&path=$encodedPath", MAX_TORRENT_BYTES, "application/x-bittorrent")
    }

    private fun downloadTorrents(results: List<DiabloResult>): Map<String, ByteArray> {
        val unique = results.distinctBy { it.downloadPath }.take(MAX_RESULTS)
        if (unique.isEmpty()) return emptyMap()
        val paths = JSONArray().apply { unique.forEach { put(it.downloadPath) } }
        val downloaded = linkedMapOf<String, ByteArray>()
        try {
            val encodedPaths = URLEncoder.encode(paths.toString(), "UTF-8")
            val response = apiGet(
                "$API_BASE?action=downloadBatch&paths=$encodedPaths",
                MAX_SEARCH_BYTES,
                "application/json"
            )
            val json = JSONObject(String(response, StandardCharsets.UTF_8))
            val rows = json.optJSONArray("results") ?: JSONArray()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val path = row.optString("path")
                val encoded = row.optString("base64")
                if (path.isNotBlank() && encoded.isNotBlank()) {
                    val bytes = Base64.decode(encoded, Base64.DEFAULT)
                    if (bytes.size in 20..MAX_TORRENT_BYTES) downloaded[path] = bytes
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Batch torrent metadata download failed: " + error.javaClass.simpleName)
        }
        // Large or unusual .torrent files omitted by the bounded batch endpoint fall back
        // to the single-item endpoint, without losing the remaining search results.
        for (result in unique) {
            if (result.downloadPath !in downloaded) {
                try {
                    downloaded[result.downloadPath] = downloadTorrent(result.downloadPath)
                } catch (error: Exception) {
                    Log.w(TAG, "Skipping unavailable torrent metadata: " + error.javaClass.simpleName)
                }
            }
        }
        return downloaded
    }

    private fun inspectMediaInfo(results: List<DiabloResult>): Map<String, MediaInfo> {
        val paths = results.map { it.detailsPath }
            .filter { it.startsWith("/") && !it.startsWith("//") }
            .distinct()
            .take(MAX_RESULTS)
        if (paths.isEmpty()) return emptyMap()
        return try {
            val encodedPaths = URLEncoder.encode(JSONArray(paths).toString(), "UTF-8")
            val response = apiGet(
                "$API_BASE?action=inspect&paths=$encodedPaths",
                MAX_SEARCH_BYTES,
                "application/json"
            )
            val json = JSONObject(String(response, StandardCharsets.UTF_8))
            val rows = json.optJSONArray("results") ?: return emptyMap()
            buildMap {
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val path = row.optString("detailsPath")
                    val nfo = row.optString("nfo")
                    if (path.isNotBlank() && nfo.isNotBlank()) {
                        MediaInfo.parse(nfo)?.let { put(path, it) }
                    }
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "NFO inspection unavailable: " + error.javaClass.simpleName)
            emptyMap()
        }
    }

    private data class ApiHttpResponse(val statusCode: Int, val body: ByteArray)

    private fun apiGet(url: String, maximumBytes: Int, accept: String): ByteArray {
        val response = apiGetResponse(url, maximumBytes, accept)
        if (response.statusCode !in 200..299) {
            val reason = if (response.statusCode == 401) "API authorization failed (HTTP 401)"
                else "DiabloTorrent API returned HTTP ${response.statusCode}"
            throw IllegalStateException(reason)
        }
        return response.body
    }

    private fun apiGetResponse(url: String, maximumBytes: Int, accept: String): ApiHttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 35_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Nuvio-DiabloTorrent/1.0")
            setRequestProperty("Accept", accept)
            setRequestProperty("Authorization", "Bearer $API_KEY")
        }
        try {
            val status = connection.responseCode
            require(connection.contentLengthLong <= maximumBytes || connection.contentLengthLong < 0) {
                "DiabloTorrent response exceeds the safety limit"
            }
            val output = ByteArrayOutputStream()
            val input = if (status in 200..299) connection.inputStream else connection.errorStream
            if (input != null) {
                input.use { stream ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= maximumBytes) {
                            "DiabloTorrent response exceeds the safety limit"
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            return ApiHttpResponse(status, output.toByteArray())
        } finally {
            connection.disconnect()
        }
    }

    private fun isVideoFile(path: String): Boolean =
        VIDEO_EXTENSIONS.split(',').any { path.endsWith(it, true) }

    private fun isSampleFile(path: String): Boolean {
        val lower = path.lowercase()
        return lower.contains("sample") || lower.contains("trailer") ||
            lower.contains("extra") || lower.contains("featurette")
    }

    private fun isAbove1080p(value: String): Boolean =
        Regex("(?i)(?:\\b(?:1440|2160|4320)p\\b|\\b(?:2k|4k|8k|uhd)\\b|ultra[ ._-]?hd)").containsMatchIn(value)

    private fun qualityLabel(value: String): String? {
        val match = Regex("(?i)\\b(1080p|720p|576p|540p|480p|360p|2160p|1440p|4k|8k|uhd)\\b")
            .find(value)?.value?.uppercase() ?: return null
        return match
    }

    private fun qualityFromRelease(value: String) = when (qualityLabel(value)?.lowercase()) {
        "1080p", "720p" -> getQualityFromString("hd")
        "576p", "540p", "480p", "360p" -> getQualityFromString("sd")
        "2160p", "1440p", "4k", "8k", "uhd" -> getQualityFromString("uhd")
        else -> {
            val token = Regex("(?i)\\b(web-dl|webrip|bluray|bdrip|dvdrip|hdtv)\\b")
                .find(value)?.value
            getQualityFromString(token)
        }
    }

    private fun parseEpisodeNumber(value: String): EpisodeNumber? {
        Regex("(?i)\\bS(\\d{1,2})[ ._-]*E(\\d{1,3})\\b").find(value)?.let {
            return EpisodeNumber(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        Regex("(?i)\\b(\\d{1,2})x(\\d{1,3})\\b").find(value)?.let {
            return EpisodeNumber(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        Regex("(?i)season[ ._-]*(\\d{1,2}).{0,12}episode[ ._-]*(\\d{1,3})").find(value)?.let {
            return EpisodeNumber(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        Regex("(?i)\\b(\\d{1,2})\\.?\\s*évad\\s*(\\d{1,3})\\.?\\s*rész\\b").find(value)?.let {
            return EpisodeNumber(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        return null
    }

    private fun parseSeasonRange(value: String): IntRange? {
        val normalized = value.replace('–', '-').replace('—', '-')
        val patterns = listOf(
            Regex("(?i)\\bS(\\d{1,2})\\s*-\\s*S?(\\d{1,2})\\b"),
            Regex("(?i)\\b(\\d{1,2})\\s*-\\s*(\\d{1,2})\\.?\\s*évad\\b"),
            Regex("(?i)\\b(\\d{1,2})\\s*-\\s*(\\d{1,2})\\b(?=.*(?:complete|season|series|évad))")
        )
        for (pattern in patterns) {
            val match = pattern.find(normalized) ?: continue
            val start = match.groupValues[1].toIntOrNull() ?: continue
            val end = match.groupValues[2].toIntOrNull() ?: continue
            if (start in 1..99 && end in start..99) return start..end
        }
        return null
    }

    private fun parseSeasonNumber(value: String): Int? {
        Regex("(?i)\\bS(\\d{1,2})(?:[ ._-]|$)").find(value)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        Regex("(?i)\\bseason[ ._-]*(\\d{1,2})\\b").find(value)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        Regex("(?i)\\b(\\d{1,2})\\.?\\s*évad\\b").find(value)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }

    private fun isSeriesRelease(value: String): Boolean =
        parseEpisodeNumber(value) != null ||
            parseSeasonNumber(value) != null ||
            Regex("(?i)\\b(complete[ ._-]*(season|series)|full[ ._-]*series)\\b").containsMatchIn(value)

    private fun cleanSeriesTitle(value: String, fallback: String): String {
        val tokens = value.replace('_', ' ').replace('.', ' ').split(Regex("\\s+")).filter { it.isNotBlank() }
        val stop = tokens.indexOfFirst { token ->
            token.matches(Regex("(?i)S\\d{1,2}(?:E\\d{1,3})?")) ||
                token.matches(Regex("(?i)\\d{1,2}x\\d{1,3}")) ||
                token.matches(Regex("(?i)(2160p|1440p|1080p|720p|480p|4k|8k|uhd|webrip|web-dl|bluray|hdtv)")) ||
                token.matches(Regex("(19|20)\\d{2}")) ||
                token.equals("complete", true) || token.equals("full", true)
        }
        val cleaned = (if (stop > 0) tokens.take(stop) else tokens).joinToString(" ").trim()
        return cleaned.ifBlank { fallback.trim() }
    }

    private fun episodeDisplayName(path: String, number: EpisodeNumber): String {
        val raw = path.substringAfterLast('/').substringBeforeLast('.')
            .replace('.', ' ').replace('_', ' ').trim()
        val cleaned = raw.replace(Regex("(?i)S\\d{1,2}[ ._-]*E\\d{1,3}"), "").trim(' ', '-', '_', '.')
        return cleaned.takeIf { it.isNotBlank() && it.length > 2 }
            ?: "S%02dE%02d".format(number.season, number.episode)
    }
}
