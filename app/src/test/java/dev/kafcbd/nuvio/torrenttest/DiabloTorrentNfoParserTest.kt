package dev.kafcbd.nuvio.torrenttest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DiabloTorrentNfoParserTest {
    @Test
    fun parsesClassicHungarianNfo() {
        val info = MediaInfo.parse("""
            Title.........: The Matrix (1999)
            Video codec...: VC-1
            Bitrate.......: 16439 Kbps
            Resolution....: 1920*1080
        """.trimIndent())
        assertNotNull(info)
        assertEquals(1920, info!!.width)
        assertEquals(1080, info.height)
        assertEquals(16.439, info.videoBitrateMbps!!, 0.001)
        assertEquals("VC-1", info.videoCodec)
    }

    @Test
    fun stripsHdrDecorationsFromCodec() {
        val info = MediaInfo.parse("""
            ███    TiTLE.........: The Matrix Revolutions (2003)                  ███
            ██     ViDEO.CODEC...: HEVC [HDR10] + [Dolby Vision RPU]              ██
            ██     BiTRATE.......: 37.9 Mbps                                      ██
            ██     RESOLUTiON....: 3840x1600                                     ██
        """.trimIndent())
        assertNotNull(info)
        assertEquals(3840, info!!.width)
        assertEquals(1600, info.height)
        assertEquals(37.9, info.videoBitrateMbps!!, 0.001)
        assertEquals("HEVC", info.videoCodec)
    }

    @Test
    fun parsesLegacyHungarianCodecFieldAndAsciiArt() {
        val info = MediaInfo.parse("""
            █████  Amivel loptam....: h264                                             █████
            █████  Ez laccik........: 720x408                                          █████
            █████  Ennyi fem kellett: 1075 Kbps                                       █████
        """.trimIndent())
        assertNotNull(info)
        assertEquals(720, info!!.width)
        assertEquals(408, info.height)
        assertEquals(1.075, info.videoBitrateMbps!!, 0.001)
        assertEquals("H.264", info.videoCodec)
    }

    @Test
    fun parsesFirstBdInfoPlaylistVideoAndOverallBitrate() {
        val info = MediaInfo.parse("""
            DISC INFO:
            PLAYLIST REPORT:
            Total Bitrate:          28.38 Mbps
            VIDEO:
            Codec                   Bitrate             Description
            -----                   -------             -----------
            VC-1 Video              16439 kbps          1080p / 23.976 fps
            * VC-1 Video            1745 kbps           480p / 23.976 fps
            AUDIO:
            Codec                   Language
            PLAYLIST REPORT:
            Total Bitrate:          5.00 Mbps
            VIDEO:
            H.264 Video             4000 kbps           720p
        """.trimIndent())
        assertNotNull(info)
        assertEquals(1920, info!!.width)
        assertEquals(1080, info.height)
        assertEquals(16.439, info.videoBitrateMbps!!, 0.001)
        assertEquals(28.38, info.overallBitrateMbps!!, 0.001)
        assertEquals("VC-1", info.videoCodec)
    }

    @Test
    fun parsesMediaInfoText() {
        val info = MediaInfo.parse("""
            General
            Complete name : movie.mkv
            Overall bit rate : 5 400 kb/s
            Video
            Format : AVC
            Width : 1 920 pixels
            Height : 1 080 pixels
            Bit rate : 4 800 kb/s
            Audio
            Format : AAC
        """.trimIndent())
        assertNotNull(info)
        assertEquals(1920, info!!.width)
        assertEquals(1080, info.height)
        assertEquals(4.8, info.videoBitrateMbps!!, 0.001)
        assertEquals(5.4, info.overallBitrateMbps!!, 0.001)
        assertEquals("H.264", info.videoCodec)
    }
}
