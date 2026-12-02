package org.fossify.gallery.helpers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class JxlMetadataHelperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun bareCodestream_wrapsLosslesslyAndRoundTripsComment() {
        val bareCodestream = byteArrayOf(
            0xFF.toByte(), 0x0A.toByte(), 0x10, 0x20, 0x30, 0x40, 0x50, 0x60
        )
        val file = tempFolder.newFile("bare.jxl")
        file.writeBytes(bareCodestream)

        assertTrue(JxlMetadataHelper.isJxl(file))
        assertNull(JxlMetadataHelper.readComment(file))

        val note = "JXL note — Тест\nLine 2"
        assertTrue(JxlMetadataHelper.writeComment(file, note, tempFolder.root))
        assertEquals(note, JxlMetadataHelper.readComment(file))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            assertEquals(listOf("JXL ", "ftyp", "Exif", "jxlc"), boxes.map { it.type })
            val jxlc = boxes.last()
            assertArrayEquals(bareCodestream, IsoBoxUtils.readRange(ch, jxlc.payloadOffset, jxlc.payloadSize.toInt()))
        }

        assertTrue(JxlMetadataHelper.writeComment(file, "Updated JXL note", tempFolder.root))
        assertEquals("Updated JXL note", JxlMetadataHelper.readComment(file))

        assertTrue(JxlMetadataHelper.writeComment(file, null, tempFolder.root))
        assertNull(JxlMetadataHelper.readComment(file))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            assertEquals(listOf("JXL ", "ftyp", "jxlc"), boxes.map { it.type })
        }
    }

    @Test
    fun containerWithExistingExif_preservesCameraTagsWhenUpdatingUserComment() {
        val bareCodestream = byteArrayOf(0xFF.toByte(), 0x0A.toByte(), 0x01, 0x02, 0x03, 0x04)
        val file = tempFolder.newFile("camera.jxl")
        val tiffBytes = buildCameraTiffFixture(
            order = ByteOrder.LITTLE_ENDIAN,
            make = "CanonTest",
            dateTimeOriginal = "2026:10:15 12:34:56",
            userComment = "Original caption"
        )

        val jxlSig = byteArrayOf(0x00, 0x00, 0x00, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)
        val ftyp = byteArrayOf(
            0x00, 0x00, 0x00, 0x14, 0x66, 0x74, 0x79, 0x70, 0x6A, 0x78, 0x6C, 0x20,
            0x00, 0x00, 0x00, 0x00, 0x6A, 0x78, 0x6C, 0x20
        )
        val exifPayload = ByteArray(4) + tiffBytes
        val exifBox = IsoBoxUtils.buildBoxHeaderBytes("Exif", exifPayload.size.toLong()) + exifPayload
        val jxlcBox = IsoBoxUtils.buildBoxHeaderBytes("jxlc", bareCodestream.size.toLong()) + bareCodestream
        file.writeBytes(jxlSig + ftyp + exifBox + jxlcBox)

        assertEquals("Original caption", JxlMetadataHelper.readComment(file))
        assertTrue(JxlMetadataHelper.writeComment(file, "Edited caption", tempFolder.root))
        assertEquals("Edited caption", JxlMetadataHelper.readComment(file))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            val exifHeader = boxes.first { it.type == "Exif" }
            val updatedPayload = IsoBoxUtils.readRange(ch, exifHeader.payloadOffset, exifHeader.payloadSize.toInt())
            val updatedTiff = updatedPayload.copyOfRange(4, updatedPayload.size)
            assertEquals("CanonTest", readAsciiTagFromIfd0(updatedTiff, TAG_MAKE))
            assertEquals("2026:10:15 12:34:56", readAsciiTagFromExifIfd(updatedTiff, TAG_DATETIME_ORIGINAL))
            assertEquals("Edited caption", JxlTiffExifCodec.readUserComment(updatedTiff))
        }

        // Clearing UserComment must leave camera EXIF tags intact.
        assertTrue(JxlMetadataHelper.writeComment(file, null, tempFolder.root))
        assertNull(JxlMetadataHelper.readComment(file))
        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            val exifHeader = boxes.first { it.type == "Exif" }
            val clearedPayload = IsoBoxUtils.readRange(ch, exifHeader.payloadOffset, exifHeader.payloadSize.toInt())
            val clearedTiff = clearedPayload.copyOfRange(4, clearedPayload.size)
            assertEquals("CanonTest", readAsciiTagFromIfd0(clearedTiff, TAG_MAKE))
            assertEquals("2026:10:15 12:34:56", readAsciiTagFromExifIfd(clearedTiff, TAG_DATETIME_ORIGINAL))
            assertNull(JxlTiffExifCodec.readUserComment(clearedTiff))
        }
    }

    @Test
    fun containerWithBigEndianTiffWithoutExifIfd_addsExifIfdAndRoundTripsUnicode() {
        val bareCodestream = byteArrayOf(0xFF.toByte(), 0x0A.toByte(), 0x09, 0x08, 0x07, 0x06)
        val file = tempFolder.newFile("big_endian.jxl")
        val beTiff = buildIfd0OnlyTiff(ByteOrder.BIG_ENDIAN, make = "SonyTest")

        val jxlSig = byteArrayOf(0x00, 0x00, 0x00, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)
        val ftyp = byteArrayOf(
            0x00, 0x00, 0x00, 0x14, 0x66, 0x74, 0x79, 0x70, 0x6A, 0x78, 0x6C, 0x20,
            0x00, 0x00, 0x00, 0x00, 0x6A, 0x78, 0x6C, 0x20
        )
        val exifPayload = ByteArray(4) + beTiff
        val exifBox = IsoBoxUtils.buildBoxHeaderBytes("Exif", exifPayload.size.toLong()) + exifPayload
        val jxlcBox = IsoBoxUtils.buildBoxHeaderBytes("jxlc", bareCodestream.size.toLong()) + bareCodestream
        file.writeBytes(jxlSig + ftyp + exifBox + jxlcBox)

        val unicodeNote = "BigEndian — Привет 🌸"
        assertTrue(JxlMetadataHelper.writeComment(file, unicodeNote, tempFolder.root))
        assertEquals(unicodeNote, JxlMetadataHelper.readComment(file))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            val exifHeader = boxes.first { it.type == "Exif" }
            val updatedPayload = IsoBoxUtils.readRange(ch, exifHeader.payloadOffset, exifHeader.payloadSize.toInt())
            val updatedTiff = updatedPayload.copyOfRange(4, updatedPayload.size)
            assertEquals("M".first().code.toByte(), updatedTiff[0])
            assertEquals("SonyTest", readAsciiTagFromIfd0(updatedTiff, TAG_MAKE))
        }
    }

    private fun buildIfd0OnlyTiff(order: ByteOrder, make: String): ByteArray {
        val makeBytes = (make + "\u0000").toByteArray(StandardCharsets.US_ASCII)
        val ifd0Offset = 8
        val ifd0Size = 2 + 12 + 4
        val makeOffset = ifd0Offset + ifd0Size
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(8).order(order)
        val endianChar = if (order == ByteOrder.LITTLE_ENDIAN) 'I'.code.toByte() else 'M'.code.toByte()
        header.put(endianChar).put(endianChar).putShort(0x002A).putInt(ifd0Offset)
        out.write(header.array())

        val ifd0 = ByteBuffer.allocate(ifd0Size).order(order)
        ifd0.putShort(1)
        ifd0.putShort(TAG_MAKE.toShort()).putShort(2).putInt(makeBytes.size).putInt(makeOffset)
        ifd0.putInt(0)
        out.write(ifd0.array())
        out.write(makeBytes)
        return out.toByteArray()
    }

    private fun buildCameraTiffFixture(
        order: ByteOrder,
        make: String,
        dateTimeOriginal: String,
        userComment: String
    ): ByteArray {
        val makeBytes = (make + "\u0000").toByteArray(StandardCharsets.US_ASCII)
        val dateBytes = (dateTimeOriginal + "\u0000").toByteArray(StandardCharsets.US_ASCII)
        val commentBytes = ("ASCII\u0000\u0000\u0000" + userComment + "\u0000").toByteArray(StandardCharsets.US_ASCII)

        val ifd0Offset = 8
        val ifd0Size = 2 + 2 * 12 + 4
        val exifIfdOffset = ifd0Offset + ifd0Size
        val exifIfdSize = 2 + 2 * 12 + 4
        val makeOffset = exifIfdOffset + exifIfdSize
        val dateOffset = makeOffset + makeBytes.size
        val commentOffset = dateOffset + dateBytes.size

        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(8).order(order)
        val endianChar = if (order == ByteOrder.LITTLE_ENDIAN) 'I'.code.toByte() else 'M'.code.toByte()
        header.put(endianChar).put(endianChar).putShort(0x002A).putInt(ifd0Offset)
        out.write(header.array())

        val ifd0 = ByteBuffer.allocate(ifd0Size).order(order)
        ifd0.putShort(2)
        ifd0.putShort(TAG_MAKE.toShort()).putShort(2).putInt(makeBytes.size).putInt(makeOffset)
        ifd0.putShort(TAG_EXIF_IFD.toShort()).putShort(4).putInt(1).putInt(exifIfdOffset)
        ifd0.putInt(0)
        out.write(ifd0.array())

        val exifIfd = ByteBuffer.allocate(exifIfdSize).order(order)
        exifIfd.putShort(2)
        exifIfd.putShort(TAG_DATETIME_ORIGINAL.toShort()).putShort(2).putInt(dateBytes.size).putInt(dateOffset)
        exifIfd.putShort(TAG_USER_COMMENT.toShort()).putShort(7).putInt(commentBytes.size).putInt(commentOffset)
        exifIfd.putInt(0)
        out.write(exifIfd.array())

        out.write(makeBytes)
        out.write(dateBytes)
        out.write(commentBytes)
        return out.toByteArray()
    }

    private fun readAsciiTagFromIfd0(tiff: ByteArray, targetTag: Int): String? {
        val order = if (tiff[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val ifd0Offset = ByteBuffer.wrap(tiff, 4, 4).order(order).int
        return readAsciiTagFromIfd(tiff, order, ifd0Offset, targetTag)
    }

    private fun readAsciiTagFromExifIfd(tiff: ByteArray, targetTag: Int): String? {
        val order = if (tiff[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val ifd0Offset = ByteBuffer.wrap(tiff, 4, 4).order(order).int
        val count = ByteBuffer.wrap(tiff, ifd0Offset, 2).order(order).short.toInt() and 0xFFFF
        for (i in 0 until count) {
            val entryOffset = ifd0Offset + 2 + i * 12
            val tag = ByteBuffer.wrap(tiff, entryOffset, 2).order(order).short.toInt() and 0xFFFF
            if (tag == TAG_EXIF_IFD) {
                val exifOffset = ByteBuffer.wrap(tiff, entryOffset + 8, 4).order(order).int
                return readAsciiTagFromIfd(tiff, order, exifOffset, targetTag)
            }
        }
        return null
    }

    private fun readAsciiTagFromIfd(tiff: ByteArray, order: ByteOrder, ifdOffset: Int, targetTag: Int): String? {
        val count = ByteBuffer.wrap(tiff, ifdOffset, 2).order(order).short.toInt() and 0xFFFF
        for (i in 0 until count) {
            val entryOffset = ifdOffset + 2 + i * 12
            val tag = ByteBuffer.wrap(tiff, entryOffset, 2).order(order).short.toInt() and 0xFFFF
            if (tag == targetTag) {
                val len = ByteBuffer.wrap(tiff, entryOffset + 4, 4).order(order).int
                val dataOffset = ByteBuffer.wrap(tiff, entryOffset + 8, 4).order(order).int
                return String(tiff, dataOffset, len, StandardCharsets.US_ASCII).trimEnd('\u0000')
            }
        }
        return null
    }

    companion object {
        private const val TAG_MAKE = 0x010F
        private const val TAG_EXIF_IFD = 0x8769
        private const val TAG_DATETIME_ORIGINAL = 0x9003
        private const val TAG_USER_COMMENT = 0x9286
    }
}
