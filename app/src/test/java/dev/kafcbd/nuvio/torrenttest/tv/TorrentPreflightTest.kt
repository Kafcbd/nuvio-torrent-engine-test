package dev.kafcbd.nuvio.torrenttest.tv

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class TorrentPreflightTest {
    private fun torrent(privateFlag: String = "i1e", announceList: String? = null): ByteArray {
        val list = announceList?.let { "13:announce-list$it" } ?: ""
        val text = "d8:announce28:https://tracker.diablotorrent.net/a4:info d6:lengthi123e4:name4:test7:private$privateFlag e$list e"
            .replace("info d", "infod")
        return text.toByteArray(Charsets.UTF_8)
    }

    @Test fun acceptsPrivateSingleTrackerAndPreservesExactInfoBytes() {
        val bytes = torrent()
        val result = TorrentPreflight.inspect(bytes)
        assertTrue(result.privateTorrent)
        assertEquals("https://tracker.diablotorrent.net/a", result.announceUrl)
        assertEquals(1, result.trackerUrls.size)
        assertEquals(
            MessageDigest.getInstance("SHA-1").digest(result.infoBytes)
                .joinToString("") { "%02x".format(it) },
            result.infoHash
        )
        assertTrue(String(bytes).contains(String(result.infoBytes)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingPrivateFlag() {
        TorrentPreflight.inspect(torrent(privateFlag = "i0e"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingPrivateFlagField() {
        val bytes = "d8:announce28:https://tracker.diablotorrent.net/a4:infod6:lengthi1e4:name1:xe e"
            .replace("xe e", "xe e")
        TorrentPreflight.inspect(bytes.toByteArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMultipleDistinctTrackers() {
        val tier = "ll28:https://tracker.diablotorrent.net/a27:https://other.example/announceee"
        TorrentPreflight.inspect(torrent(announceList = tier))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonCanonicalOrTrailingData() {
        TorrentPreflight.inspect(torrent() + "garbage".toByteArray())
    }
}
