package org.fossify.gallery.mjpeg

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("MagicNumber")
class MjpegThumbnailExtractorTest {
    private val ebmlHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

    @Test
    fun isMjpegHeader_matchesMjpegAndMpngAndRejectsNonEbml() {
        val mjpeg = ebmlHeader + ByteArray(16) + "V_MJPEG".toByteArray(Charsets.US_ASCII)
        val mpng = ebmlHeader + ByteArray(16) + "MPNG".toByteArray(Charsets.US_ASCII)
        val h264 = ebmlHeader + ByteArray(16) + "V_MPEG4/ISO/AVC".toByteArray(Charsets.US_ASCII)
        val notEbml = "ftypisom".toByteArray(Charsets.US_ASCII) + "V_MJPEG".toByteArray(Charsets.US_ASCII)

        assertTrue(MjpegThumbnailExtractor.isMjpegHeader(mjpeg, mjpeg.size))
        assertTrue(MjpegThumbnailExtractor.isMjpegHeader(mpng, mpng.size))
        assertFalse(MjpegThumbnailExtractor.isMjpegHeader(h264, h264.size))
        assertFalse(MjpegThumbnailExtractor.isMjpegHeader(notEbml, notEbml.size))
        assertFalse(MjpegThumbnailExtractor.isMjpegHeader(ebmlHeader, ebmlHeader.size))
    }

    @Test
    fun findPngBytesWithOffset_extractsBoundedPngFrame() {
        val prefix = byteArrayOf(0x01, 0x02, 0x03)
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x00,
            'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(),
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
        )
        val trailer = byteArrayOf(0x11, 0x22)
        val buf = prefix + png + trailer

        val found = MjpegThumbnailExtractor.findPngBytesWithOffset(buf, buf.size)
        assertNotNull(found)
        assertEquals(prefix.size, found!!.first)
        assertArrayEquals(png, found.second)
        assertNull(MjpegThumbnailExtractor.findPngBytesWithOffset(buf, prefix.size + png.size - 1))
    }

    @Test
    fun findJpegBytesWithOffset_extractsFrameAcrossByteStuffing() {
        val prefix = byteArrayOf(0x09, 0x08)
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08,
            0xFF.toByte(), 0x00, 0x12, 0x34,
            0xFF.toByte(), 0xD9.toByte()
        )
        val buf = prefix + jpeg + byteArrayOf(0x77)

        val found = MjpegThumbnailExtractor.findJpegBytesWithOffset(buf, buf.size)
        assertNotNull(found)
        assertEquals(prefix.size, found!!.first)
        assertArrayEquals(jpeg, found.second)
    }

    @Test
    fun findJpegBytesWithOffset_returnsNullWhenIncomplete() {
        val incomplete = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08
        )
        assertNull(MjpegThumbnailExtractor.findJpegBytesWithOffset(incomplete, incomplete.size))
    }
}
