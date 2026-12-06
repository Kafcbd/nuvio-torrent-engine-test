package dev.kafcbd.nuvio.torrenttest.tv

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class TorrentPreflightTest {
    private val tracker = "https://tracker.diablotorrent.net/announce"

    private fun bstr(value: String): String = "${value.toByteArray(Charsets.UTF_8).size}:$value"
    private fun torrent(
        privateField: String? = "i1e",
        extraTrackers: List<String> = emptyList(),
        trackerUrl: String = tracker
    ): ByteArray {
        val infoFields = "6:lengthi123e4:name4:test" +
            (privateField?.let { "7:private$it" } ?: "")
        val info = "d$infoFields" + "e"
        val announceList = if (extraTrackers.isEmpty()) "" else {
            "13:announce-list" + "l" + "l" +
                (listOf(tracker) + extraTrackers).joinToString("") { bstr(it) } +
                "ee"
        }
        return ("d8:announce" + bstr(trackerUrl) + announceList +
            "4:info" + info + "e").toByteArray(Charsets.UTF_8)
    }

    @Test fun acceptsPrivateSingleTrackerAndPreservesExactInfoBytes() {
        val bytes = torrent()
        val result = TorrentPreflight.inspect(bytes)
        assertTrue(result.privateTorrent)
        assertEquals(tracker, result.announceUrl)
        assertEquals(listOf(tracker), result.trackerUrls)
        assertEquals(
            MessageDigest.getInstance("SHA-1").digest(result.infoBytes)
                .joinToString("") { "%02x".format(it) },
            result.infoHash
        )
        assertTrue(String(bytes, Charsets.UTF_8).contains(String(result.infoBytes, Charsets.UTF_8)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPrivateFlagZero() {
        TorrentPreflight.inspect(torrent(privateField = "i0e"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingPrivateFlag() {
        TorrentPreflight.inspect(torrent(privateField = null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMultipleDistinctTrackers() {
        TorrentPreflight.inspect(torrent(extraTrackers = listOf("https://other.example/announce")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonDiabloTrackerHost() {
        TorrentPreflight.inspect(torrent(trackerUrl = "https://tracker.other.example/announce"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTrailingBytes() {
        TorrentPreflight.inspect(torrent() + "garbage".toByteArray())
    }
}
