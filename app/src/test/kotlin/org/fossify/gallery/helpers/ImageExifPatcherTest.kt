package org.fossify.gallery.helpers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

class ImageExifPatcherTest {
    @Test
    fun jpeg_roundTripsMultilineAndUnicodeCommentWithoutApp1Corruption() {
        val minimalJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 0x4A, 0x46, 0x49, 0x46,
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x00,
            0x11, 0x22, 0x33,
            0xFF.toByte(), 0xD9.toByte()
        )
        assertNull(ImageExifPatcher.readUserComment(ByteArrayInputStream(minimalJpeg)))

        val asciiMultiline = "First line\nSecond line\nThird line"
        val withAscii = ImageExifPatcher.patchComment(minimalJpeg, asciiMultiline)!!
        assertEquals(asciiMultiline, ImageExifPatcher.readUserComment(ByteArrayInputStream(withAscii)))

        val unicodeMultiline = "Строка 1 — Привет\nLine 2 🌸"
        val withUnicode = ImageExifPatcher.patchComment(withAscii, unicodeMultiline)!!
        assertEquals(unicodeMultiline, ImageExifPatcher.readUserComment(ByteArrayInputStream(withUnicode)))

        val cleared = ImageExifPatcher.patchComment(withUnicode, null)!!
        assertNull(ImageExifPatcher.readUserComment(ByteArrayInputStream(cleared)))
        assertArrayEquals(minimalJpeg, cleared)
    }

    @Test
    fun png_roundTripsMultilineAndUnicodeInExifChunk() {
        val minimalPng = buildMinimalPng()
        assertNull(ImageExifPatcher.readUserComment(ByteArrayInputStream(minimalPng)))

        val note = "PNG note line 1\nLine 2 — Тест"
        val withNote = ImageExifPatcher.patchComment(minimalPng, note)!!
        assertEquals(note, ImageExifPatcher.readUserComment(ByteArrayInputStream(withNote)))

        val updatedNote = "Updated\nMulti-line"
        val updated = ImageExifPatcher.patchComment(withNote, updatedNote)!!
        assertEquals(updatedNote, ImageExifPatcher.readUserComment(ByteArrayInputStream(updated)))

        val cleared = ImageExifPatcher.patchComment(updated, null)!!
        assertNull(ImageExifPatcher.readUserComment(ByteArrayInputStream(cleared)))
        assertArrayEquals(minimalPng, cleared)
    }

    @Test
    fun webpWithExifChunk_roundTripsMultilineAndUnicodeComment() {
        val vp8Payload = ByteArray(10) { it.toByte() }
        val vp8xFlags = ByteArray(10).also { it[0] = 0x08 }
        val dummyTiff = JxlTiffExifCodec.updateTiffUserComment(null, "Seed")
        val webp = buildWebp(vp8xFlags, vp8Payload, dummyTiff)

        assertEquals("Seed", ImageExifPatcher.readUserComment(ByteArrayInputStream(webp)))

        val multiline = "Line A\nLine B\nТест 🌿"
        val patched = ImageExifPatcher.patchComment(webp, multiline)!!
        assertEquals(multiline, ImageExifPatcher.readUserComment(ByteArrayInputStream(patched)))

        val cleared = ImageExifPatcher.patchComment(patched, null)!!
        assertNull(ImageExifPatcher.readUserComment(ByteArrayInputStream(cleared)))
        assertNotNull(cleared)
    }

    private fun buildMinimalPng(): ByteArray {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr = pngChunk("IHDR", ByteArray(13))
        val idat = pngChunk("IDAT", byteArrayOf(0x78, 0x9C.toByte(), 0x03, 0x00, 0x00, 0x00, 0x00, 0x01))
        val iend = pngChunk("IEND", ByteArray(0))
        return signature + ihdr + idat + iend
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }.value.toInt()
        val buf = ByteBuffer.allocate(12 + data.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(data.size).put(typeBytes).put(data).putInt(crc)
        return buf.array()
    }

    private fun buildWebp(vp8x: ByteArray, vp8: ByteArray, exif: ByteArray): ByteArray {
        val chunks = ByteArrayOutputStream()
        chunks.write(riffChunk("VP8X", vp8x))
        chunks.write(riffChunk("VP8 ", vp8))
        chunks.write(riffChunk("EXIF", exif))
        val body = chunks.toByteArray()
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(StandardCharsets.US_ASCII))
        hdr.putInt(4 + body.size)
        hdr.put("WEBP".toByteArray(StandardCharsets.US_ASCII))
        return hdr.array() + body
    }

    private fun riffChunk(fourCc: String, data: ByteArray): ByteArray {
        val pad = data.size and 1
        val buf = ByteBuffer.allocate(8 + data.size + pad).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(fourCc.toByteArray(StandardCharsets.US_ASCII)).putInt(data.size).put(data)
        if (pad == 1) buf.put(0)
        return buf.array()
    }
}
