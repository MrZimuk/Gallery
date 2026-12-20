package org.fossify.gallery.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("MagicNumber")
class Mp4RecovererHeaderTest {
    private fun ftypAndCtts(version: Int, flags: Int): ByteArray {
        val ftyp = byteArrayOf(
            0x00, 0x00, 0x00, 0x10,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x00, 0x00
        )
        val ctts = byteArrayOf(
            'c'.code.toByte(), 't'.code.toByte(), 't'.code.toByte(), 's'.code.toByte(),
            version.toByte(),
            ((flags ushr 16) and 0xFF).toByte(),
            ((flags ushr 8) and 0xFF).toByte(),
            (flags and 0xFF).toByte(),
            0x00, 0x00, 0x00, 0x00
        )
        return ftyp + ctts
    }

    @Test
    fun version0WithNonZeroFlags_isDetectedAsMalformed() {
        val header = ftypAndCtts(version = 0, flags = 0x000001)
        assertTrue(Mp4Recoverer.hasMalformedCttsHeader(header, header.size))
    }

    @Test
    fun version0WithZeroFlags_isValid() {
        val header = ftypAndCtts(version = 0, flags = 0)
        assertFalse(Mp4Recoverer.hasMalformedCttsHeader(header, header.size))
    }

    @Test
    fun version1WithNonZeroFlags_isValid() {
        val header = ftypAndCtts(version = 1, flags = 0x000001)
        assertFalse(Mp4Recoverer.hasMalformedCttsHeader(header, header.size))
    }

    @Test
    fun nonFtypOrShortBuffer_isRejectedSafely() {
        val nonMp4 = ftypAndCtts(version = 0, flags = 1).apply {
            this[4] = 'x'.code.toByte()
        }
        assertFalse(Mp4Recoverer.hasMalformedCttsHeader(nonMp4, nonMp4.size))
        assertFalse(Mp4Recoverer.hasMalformedCttsHeader(nonMp4, 12))
    }
}
