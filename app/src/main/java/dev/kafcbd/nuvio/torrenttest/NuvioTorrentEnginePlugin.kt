package dev.kafcbd.nuvio.torrenttest

import android.content.Context
import android.util.Log
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioUploadMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "NuvioTorrentTest"
private const val TEST_TORRENT_URL = "https://webtorrent.io/torrents/big-buck-bunny.torrent"
private const val MAX_TORRENT_BYTES = 4 * 1024 * 1024

@CloudstreamPlugin
class NuvioTorrentEnginePlugin : Plugin() {
    override fun load(context: Context) {
        // Register the scraper before touching the native engine. The host needs
        // the MainAPI even when engine initialization is unavailable; engine
        // startup is deferred until the user actually opens the returned stream.
        registerMainAPI(NuvioTorrentTestApi())
        EngineHolder.setContext(context.applicationContext)
        Log.i(TAG, "Plugin loaded; MainAPI registered; native engine startup deferred")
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
        val root = File(context.filesDir, "nuvio-torrent-engine-test")
        val cache = File(context.cacheDir, "nuvio-torrent-engine-test")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(cache, "cache").apply { mkdirs() }
        instance = NuvioEngine.create(
            NuvioEngineConfig(
                dataDirectory = dataDir,
                cacheDirectory = cacheDir,
                memoryCacheCapacityBytes = 16L * 1024L * 1024L,
                diskCacheCapacityBytes = 256L * 1024L * 1024L,
                torrentProfile = NuvioTorrentProfile.Balanced,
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

private class NuvioTorrentTestApi : MainAPI() {
    override var name = "Nuvio Torrent Engine Test"
    override var mainUrl = "https://webtorrent.io"
    override val supportedTypes = setOf(TvType.Movie)

    override suspend fun search(query: String): List<SearchResponse> {
        // Nuvio's movie-source diagnostics invoke DEX search with the movie title
        // (for TMDB 603 this is "The Matrix"), not with our plugin's test name.
        // Match the explicit Matrix test target as well as manual test searches.
        val normalized = query.trim().lowercase()
        val isMatrixTest = normalized.contains("matrix") ||
            normalized.contains("mátrix") ||
            normalized == "603"
        val isManualTest = normalized.contains("nuvio") ||
            normalized.contains("engine") ||
            normalized.contains("torrent") ||
            normalized.contains("big buck bunny")
        if (!isMatrixTest && !isManualTest) {
            Log.d(TAG, "Ignoring non-test search query")
            return emptyList()
        }

        Log.i(TAG, "Returning native-engine sample for supported test query")
        return listOf(
            newMovieSearchResponse(
                // ExternalExtensionRunner rejects results whose title does not
                // match the TMDB title (minimum similarity 0.5). Keep the
                // diagnostic query as the result title; the sample name is
                // displayed only after the result is opened.
                name = query.trim(),
                url = "nuvio-engine-test://big-buck-bunny",
                type = TvType.Movie
            )
        )
    }

    override suspend fun load(url: String) = newMovieLoadResponse(
        name = "Big Buck Bunny — Nuvio native engine test",
        url = url,
        type = TvType.Movie,
        dataUrl = url
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val engine = EngineHolder.requireEngine()
        val torrentId = engine.addTorrent(downloadTorrent(TEST_TORRENT_URL))
        val video = engine.files(torrentId).firstOrNull {
            it.path.endsWith(".mp4", true) ||
                it.path.endsWith(".mkv", true) ||
                it.path.endsWith(".webm", true)
        } ?: error("The public test torrent contains no supported video file")

        val stream = engine.prepareStream(
            torrentId = torrentId,
            fileIndex = video.index,
            filenameHint = video.path.substringAfterLast('/')
        )
        callback(
            newExtractorLink(
                source = name,
                name = "Big Buck Bunny — native torrent engine",
                url = stream.url
            )
        )
        Log.i(TAG, "Native engine prepared a local stream for the public test torrent")
        true
    }

    private fun downloadTorrent(url: String): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NuvioTorrentEngineTest/0.1")
        }
        try {
            val status = connection.responseCode
            check(status in 200..299) { "Test torrent download returned HTTP $status" }
            require(connection.contentLengthLong <= MAX_TORRENT_BYTES) {
                "Test torrent exceeds the 4 MiB safety limit"
            }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_TORRENT_BYTES) {
                        "Test torrent exceeds the 4 MiB safety limit"
                    }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        } finally {
            connection.disconnect()
        }
    }
}
