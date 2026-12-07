package dev.kafcbd.nuvio.torrenttest.tv

import dev.kafcbd.nuvio.torrenttest.MediaInfo
import org.junit.Assert.*
import org.junit.Test

class MediaInfoTest {
    @Test fun parsesVideoResolutionAndBitrateFromNfo() {
        val nfo = """
            General
            Format : Matroska
            Overall bit rate : 4 700 kb/s

            Video
            Format : AVC
            Width : 1 920 pixels
            Height : 1 080 pixels
            Bit rate : 4 500 kb/s

            Audio
            Format : AAC
            Bit rate : 192 kb/s
        """.trimIndent()

        val info = MediaInfo.parse(nfo) ?: error("MediaInfo was not parsed")
        assertEquals(1920, info.width)
        assertEquals(1080, info.height)
        assertEquals(4.5, info.videoBitrateMbps!!, 0.01)
        assertEquals(4.7, info.overallBitrateMbps!!, 0.01)
        assertEquals("H.264", info.videoCodec)
        assertFalse(info.above1080p)
    }

    @Test fun detectsResolutionAboveFullHd() {
        val nfo = """
            Video
            Format : HEVC
            Width : 3 840 pixels
            Height : 2 160 pixels
            Bit rate : 12 000 kb/s
        """.trimIndent()

        val info = MediaInfo.parse(nfo) ?: error("MediaInfo was not parsed")
        assertTrue(info.above1080p)
        assertEquals(12.0, info.videoBitrateMbps!!, 0.01)
    }

    @Test fun returnsNullWhenNfoHasNoVideoMetadata() {
        assertNull(MediaInfo.parse("Uploaded by user\nNo technical report available"))
    }
}
