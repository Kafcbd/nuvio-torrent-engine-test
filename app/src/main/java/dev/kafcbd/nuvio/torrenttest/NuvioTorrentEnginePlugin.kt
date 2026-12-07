package dev.kafcbd.nuvio.torrenttest

import android.content.Context
import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.MainAPI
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
import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioUploadMode
import dev.kafcbd.nuvio.torrenttest.tv.TorrentPreflight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private const val TAG = "DiabloTorrentNuvio"
private const val API_BASE = "https://tv-git-feature-diablotorrent-api-kd-ef8e.vercel.app/api/diablotorrent"
private val API_KEY: String by lazy {
    val encoded = "EzE9dxRrMw4+LztiLQgxDzI5KigiHz5oHQkpFzNuNxEROAINKBAtIDcNMwoJGTURDj4QFSIdLWgtaQ8xA280Iw=="
    val scrambled = Base64.decode(encoded, Base64.DEFAULT)
    String(scrambled.map { (it.toInt() xor 0x5A).toByte() }.toByteArray(), StandardCharsets.UTF_8)
}
private const val MAX_TORRENT_BYTES = 4 * 1024 * 1024
private const val MAX_SEARCH_BYTES = 4 * 1024 * 1024
private const val MAX_RESULTS = 100
private const val VIDEO_EXTENSIONS = ".mkv,.mp4,.m4v,.avi,.webm,.mov,.ts,.m2ts"

@CloudstreamPlugin
class NuvioTorrentEnginePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DiabloTorrentApi())
        EngineHolder.setContext(context.applicationContext)
        Log.i(TAG, "DiabloTorrent provider loaded; native engine startup deferred")
    }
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
            NuvioEngineConfig(
                dataDirectory = dataDir,
                cacheDirectory = cacheDir,
                memoryCacheCapacityBytes = 16L * 1024L * 1024L,
                diskCacheCapacityBytes = 512L * 1024L * 1024L,
                torrentProfile = NuvioTorrentProfile.Fast,
                storageMode = NuvioStorageMode.Disk,
                memoryStorageCapacityBytes = 256L * 1024L * 1024L,
                listenPort = 0,
                uploadMode = NuvioUploadMode.Disabled,
                streamInactivityTimeoutMilliseconds = 600_000
            ),
            Dispatchers.IO
        )
    }

    fun requireEngine(): NuvioEngine {
        instance?.let { return it }
        initialize()
        return instance ?: error("Native engine initialization completed without an engine instance")
    }
}

private data class DiabloResult(
    val title: String,
    val downloadPath: String,
    val detailsPath: String,
    val seeders: Int,
    val leechers: Int,
    val size: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("downloadPath", downloadPath)
        .put("detailsPath", detailsPath)
        .put("seeders", seeders)
        .put("leechers", leechers)
        .put("size", size)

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
                size = json.optString("size")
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

private data class MediaInfo(
    val width: Int?,
    val height: Int?,
    val videoBitrateMbps: Double?,
    val overallBitrateMbps: Double?,
    val videoCodec: String?
) {
    val above1080p: Boolean get() = (width ?: 0) > 1920 || (height ?: 0) > 1080
    fun label(): String {
        val resolution = if (width != null && height != null) "${width}x${height}" else null
        val rate = videoBitrateMbps ?: overallBitrateMbps
        val rateText = rate?.let { String.format(java.util.Locale.US, "%.1f Mbps", it) }
        return listOfNotNull(resolution, rateText, videoCodec).joinToString(" · ")
    }

    companion object {
        fun parse(nfo: String): MediaInfo? {
            if (nfo.isBlank()) return null
            val lines = nfo.replace("\r", "").lines()
            val videoStart = lines.indexOfFirst { it.trim().equals("Video", true) }
            val audioStart = if (videoStart >= 0) lines.indexOfFirstFrom(videoStart + 1) { it.trim().equals("Audio", true) } else -1
            val videoLines = if (videoStart >= 0) lines.subList(videoStart, if (audioStart > videoStart) audioStart else lines.size) else lines
            fun number(pattern: Regex, source: List<String>): Int? =
                source.firstNotNullOfOrNull { line -> pattern.find(line)?.groupValues?.getOrNull(1)?.replace(",", "")?.replace(" ", "")?.toIntOrNull() }
            fun bitrate(source: List<String>): Double? {
                val regex = Regex("(?i)\\b(?:Bit rate|Bitrate)\\s*:\\s*([0-9][0-9 ,.]*?)\\s*(kb/s|kbit/s|mb/s|mbit/s)")
                return source.firstNotNullOfOrNull { line ->
                    val m = regex.find(line) ?: return@firstNotNullOfOrNull null
                    val value = m.groupValues[1].replace(" ", "").replace(",", "").toDoubleOrNull() ?: return@firstNotNullOfOrNull null
                    if (m.groupValues[2].lowercase().startsWith("k")) value / 1000.0 else value
                }
            }
            val width = number(Regex("(?i)Width\\s*:\\s*([0-9, ]+)"), videoLines)
            val height = number(Regex("(?i)Height\\s*:\\s*([0-9, ]+)"), videoLines)
            val codec = videoLines.firstNotNullOfOrNull { line ->
                Regex("(?i)(?:Format|Codec ID)\\s*:\\s*(.+)").find(line)?.groupValues?.get(1)?.trim()?.take(40)
            }
            val videoRate = bitrate(videoLines)
            val overallRate = bitrate(lines.filter { it.contains("Overall bit rate", true) })
            if (width == null && height == null && videoRate == null && overallRate == null && codec == null) return null
            return MediaInfo(width, height, videoRate, overallRate, codec)
        }

        private inline fun <T> List<T>.indexOfFirstFrom(start: Int, predicate: (T) -> Boolean): Int {
            for (i in start until size) if (predicate(this[i])) return i
            return -1
        }
    }
}

private data class EpisodeNumber(val season: Int, val episode: Int)

private class DiabloTorrentApi : MainAPI() {
    override var name = "DiabloTorrent — Nuvio TV"
    override var mainUrl = "https://diablotorrent.net"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override suspend fun search(query: String): List<SearchResponse> = withContext(Dispatchers.IO) {
        val keywords = query.trim().take(160)
        if (keywords.isBlank()) return@withContext emptyList()

        try {
            val response = apiGet(
                "$API_BASE?action=search&q=" + URLEncoder.encode(keywords, "UTF-8"),
                MAX_SEARCH_BYTES,
                "application/json"
            )
            val json = JSONObject(String(response, StandardCharsets.UTF_8))
            val rows = json.optJSONArray("results") ?: return@withContext emptyList()
            val found = ArrayList<SearchResponse>(minOf(rows.length(), MAX_RESULTS))

            for (index in 0 until minOf(rows.length(), MAX_RESULTS)) {
                val row = rows.optJSONObject(index) ?: continue
                val title = row.optString("title").trim()
                val path = row.optString("downloadPath")
                if (title.isBlank() || !path.startsWith("/") || path.startsWith("//")) continue
                if (isAbove1080p(title)) continue

                val result = DiabloResult(
                    title = title,
                    downloadPath = path,
                    seeders = row.optInt("seeders"),
                    leechers = row.optInt("leechers"),
                    size = row.optString("size")
                )
                val year = Regex("(?:19|20)\\d{2}").find(title)?.value?.toIntOrNull()
                val quality = qualityFromRelease(title)
                val releaseEpisode = parseEpisodeNumber(title)
                val series = isSeriesRelease(title)

                if (series) {
                    val seriesName = cleanSeriesTitle(title, keywords)
                    found += newTvSeriesSearchResponse(
                        name = seriesName,
                        url = result.toPluginUrl(),
                        type = TvType.TvSeries,
                        fix = false
                    ) {
                        this.year = year
                        this.quality = quality
                    }
                } else {
                    found += newMovieSearchResponse(
                        name = keywords,
                        url = result.toPluginUrl(),
                        type = TvType.Movie,
                        fix = false
                    ) {
                        this.year = year
                        this.quality = quality
                    }
                }
            }

            Log.i(TAG, "Tracker search completed; " + found.size + " result(s)")
            found
        } catch (error: Exception) {
            Log.w(TAG, "DiabloTorrent search failed: " + error.javaClass.simpleName)
            emptyList()
        }
    }

    override suspend fun load(url: String) = withContext(Dispatchers.IO) {
        if (url.startsWith("diablo-episode://")) {
            throw IllegalArgumentException("Select the series first, then open an episode")
        }
        val result = DiabloResult.fromPluginUrl(url)
        if (!isSeriesRelease(result.title)) {
            return@withContext newMovieLoadResponse(
                name = result.title,
                url = url,
                type = TvType.Movie,
                dataUrl = url
            )
        }

        val torrentBytes = downloadTorrent(result.downloadPath)
        val preflight = TorrentPreflight.inspect(torrentBytes)
        val candidates = preflight.files.filter { file ->
            isVideoFile(file.path) && !isAbove1080p(file.path) && !isSampleFile(file.path)
        }
        require(candidates.isNotEmpty()) {
            "This series torrent has no supported video files at 1080p or below"
        }

        val releaseNumber = parseEpisodeNumber(result.title)
        val seasonFallback = parseSeasonNumber(result.title) ?: releaseNumber?.season ?: 1
        val episodes = candidates.mapIndexed { index, file ->
            val number = parseEpisodeNumber(file.path)
                ?: releaseNumber
                ?: EpisodeNumber(seasonFallback, index + 1)
            val episodeTitle = episodeDisplayName(file.path, number)
            val selection = EpisodeSelection(
                downloadPath = result.downloadPath,
                filePath = file.path,
                title = episodeTitle,
                season = number.season,
                episode = number.episode,
                quality = qualityLabel(result.title + " " + file.path)
            )
            this@DiabloTorrentApi.newEpisode(selection.encode(), {
                name = episodeTitle
                season = number.season
                episode = number.episode
            }, false)
        }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 1 }, { it.name ?: "" }))

        require(episodes.isNotEmpty()) { "No playable episodes were found in this torrent" }
        newTvSeriesLoadResponse(
            name = cleanSeriesTitle(result.title, result.title),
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
        val episode = if (data.startsWith("diablo-episode://")) EpisodeSelection.decode(data) else null
        val result = if (episode == null) DiabloResult.fromPluginUrl(data) else null
        val downloadPath = episode?.downloadPath ?: result!!.downloadPath
        val torrentBytes = downloadTorrent(downloadPath)

        // Verify the original private metadata and preserve its exact bytes.
        val preflight = TorrentPreflight.inspect(torrentBytes)
        val trackerHost = URI(preflight.announceUrl).host?.lowercase()
            ?: error("Private torrent has no valid tracker host")
        require(trackerHost == "diablotorrent.net" || trackerHost.endsWith(".diablotorrent.net")) {
            "Rejected: torrent announce URL is not a DiabloTorrent tracker"
        }
        require(preflight.privateTorrent && preflight.trackerUrls.size == 1) {
            "Rejected: torrent must be private and use one tracker URL"
        }

        val engine = EngineHolder.requireEngine()
        val torrentId = engine.addTorrent(torrentBytes)
        val videos = engine.files(torrentId).filter { file ->
            isVideoFile(file.path) && !isAbove1080p(file.path)
        }
        val video = if (episode != null) {
            videos.firstOrNull { it.path == episode.filePath }
                ?: error("The selected episode file is not available in the verified torrent")
        } else {
            videos
                .filterNot { file -> isSampleFile(file.path) }
                .maxByOrNull { it.size }
                ?: videos.maxByOrNull { it.size }
                ?: error("The selected private torrent contains no supported video file at 1080p or below")
        }

        val stream = engine.prepareStream(
            torrentId = torrentId,
            fileIndex = video.index,
            filenameHint = video.path.substringAfterLast('/')
        )
        val displayTitle = episode?.title ?: result!!.title
        val quality = episode?.quality ?: qualityLabel(displayTitle + " " + video.path)
        callback(
            newExtractorLink(
                source = name,
                name = displayTitle + " — " + (quality ?: "up to 1080p") + " / DiabloTorrent",
                url = stream.url
            )
        )
        Log.i(TAG, "Private torrent accepted; native loopback stream prepared (" + preflight.infoHash.take(8) + "…)")
        true
    }

    private fun downloadTorrent(path: String): ByteArray {
        require(path.startsWith("/") && !path.startsWith("//")) { "Invalid tracker download path" }
        val encodedPath = URLEncoder.encode(path, "UTF-8")
        return apiGet("$API_BASE?action=download&path=$encodedPath", MAX_TORRENT_BYTES, "application/x-bittorrent")
    }

    private fun apiGet(url: String, maximumBytes: Int, accept: String): ByteArray {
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
            if (status !in 200..299) {
                val reason = if (status == 401) "API authorization failed" else "DiabloTorrent API returned HTTP $status"
                throw IllegalStateException(reason)
            }
            require(connection.contentLengthLong <= maximumBytes) {
                "DiabloTorrent response exceeds the safety limit"
            }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= maximumBytes) {
                        "DiabloTorrent response exceeds the safety limit"
                    }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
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
        return null
    }

    private fun parseSeasonNumber(value: String): Int? {
        Regex("(?i)\\bS(\\d{1,2})(?:[ ._-]|$)").find(value)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        Regex("(?i)\\bseason[ ._-]*(\\d{1,2})\\b").find(value)?.let {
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
