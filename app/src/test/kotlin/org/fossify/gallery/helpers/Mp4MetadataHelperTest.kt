package org.fossify.gallery.helpers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class Mp4MetadataHelperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun box(type: String, payload: ByteArray): ByteArray {
        val header = IsoBoxUtils.buildBoxHeaderBytes(type, payload.size.toLong())
        return header + payload
    }

    private fun ftypBox(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("isom".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(ByteArray(4))
        out.write("isommp42".toByteArray(StandardCharsets.ISO_8859_1))
        return box("ftyp", out.toByteArray())
    }

    private fun mvhdBox(): ByteArray = box("mvhd", ByteArray(100) { (it and 0x7F).toByte() })

    private fun mdatPayload(size: Int = 512): ByteArray = ByteArray(size) { ((it * 7) and 0xFF).toByte() }

    private fun findBoxPayload(file: File, type: String): ByteArray? {
        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size()) ?: return null
            val b = boxes.firstOrNull { it.type == type } ?: return null
            return IsoBoxUtils.readRange(ch, b.payloadOffset, b.payloadSize.toInt())
        }
    }

    @Test
    fun moovAtEnd_writeReadUpdateClear_preservesMdat() {
        val mdatData = mdatPayload(1024)
        val file = tempFolder.newFile("end_moov.mp4")
        file.writeBytes(ftypBox() + box("mdat", mdatData) + box("moov", mvhdBox()))

        assertNull(Mp4MetadataHelper.readComment(file))

        val utf8Note = "Vacation in Алматы\nLine 2 🎥"
        assertTrue(Mp4MetadataHelper.writeComment(file, utf8Note))
        assertEquals(utf8Note, Mp4MetadataHelper.readComment(file))
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))

        val shorterNote = "Short"
        assertTrue(Mp4MetadataHelper.writeComment(file, shorterNote))
        assertEquals(shorterNote, Mp4MetadataHelper.readComment(file))
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))

        assertTrue(Mp4MetadataHelper.writeComment(file, null))
        assertNull(Mp4MetadataHelper.readComment(file))
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))
    }

    @Test
    fun moovAtFront_withoutFreeSpace_relocatesToEofAndUpdatesInPlaceAfterwards() {
        val mdatData = mdatPayload(2048)
        val file = tempFolder.newFile("front_moov.mp4")
        file.writeBytes(ftypBox() + box("moov", mvhdBox()) + box("mdat", mdatData))

        val note1 = "First note on front-moov MP4"
        assertTrue(Mp4MetadataHelper.writeComment(file, note1))
        assertEquals(note1, Mp4MetadataHelper.readComment(file))
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            assertEquals(listOf("ftyp", "free", "mdat", "moov"), boxes.map { it.type })
        }

        val sizeAfterFirst = file.length()
        val note2 = "Second note updates cleanly at EOF!"
        assertTrue(Mp4MetadataHelper.writeComment(file, note2))
        assertEquals(note2, Mp4MetadataHelper.readComment(file))
        assertTrue(file.length() <= sizeAfterFirst)
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))
        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            assertEquals(listOf("ftyp", "free", "mdat", "moov"), boxes.map { it.type })
        }
    }

    @Test
    fun moovAtFront_withAdjacentFreeBox_updatesInPlaceWithoutRelocating() {
        val mdatData = mdatPayload(512)
        val file = tempFolder.newFile("front_free.mp4")
        val initialBytes = ftypBox() + box("moov", mvhdBox()) + box("free", ByteArray(512)) + box("mdat", mdatData)
        file.writeBytes(initialBytes)

        assertTrue(Mp4MetadataHelper.writeComment(file, "Fits in adjacent free box"))
        assertEquals("Fits in adjacent free box", Mp4MetadataHelper.readComment(file))
        assertEquals(initialBytes.size.toLong(), file.length())
        assertArrayEquals(mdatData, findBoxPayload(file, "mdat"))

        RandomAccessFile(file, "r").use { raf ->
            val ch = FileChannelBoxChannel(raf.channel)
            val boxes = IsoBoxUtils.scanTopLevelBoxes(ch, ch.size())!!
            assertEquals(listOf("ftyp", "moov", "free", "mdat"), boxes.map { it.type })
        }
    }

    @Test
    fun fragmentedMp4_isSafelyRejectedWithoutModification() {
        val file = tempFolder.newFile("fragmented.mp4")
        val mvex = box("mvex", ByteArray(16))
        val original = ftypBox() + box("moov", mvhdBox() + mvex) + box("mdat", mdatPayload(64))
        file.writeBytes(original)

        val threw = try {
            Mp4MetadataHelper.writeComment(file, "Should fail")
            false
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue(threw)
        assertArrayEquals(original, file.readBytes())
        assertFalse(Mp4MetadataHelper.readComment(file) != null)
    }

    @Test
    fun descFallback_readsDescAndClearsBoth() {
        val dataPayload = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(1)
            putInt(0)
            put("Hello".toByteArray(StandardCharsets.UTF_8))
        }.array()
        val ilst = box("ilst", box("desc", box("data", dataPayload)))
        val hdlr = box("hdlr", ByteArray(25))
        val meta = box("meta", ByteArray(4) + hdlr + ilst)
        val udta = box("udta", meta)
        val file = tempFolder.newFile("desc_fallback.mp4")
        file.writeBytes(ftypBox() + box("mdat", mdatPayload(64)) + box("moov", mvhdBox() + udta))

        assertEquals("Hello", Mp4MetadataHelper.readComment(file))
        assertTrue(Mp4MetadataHelper.writeComment(file, null))
        assertNull(Mp4MetadataHelper.readComment(file))
    }
}
