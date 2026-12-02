package org.fossify.gallery.helpers

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/**
 * Reads and writes UTF-8 text notes in ISOBMFF (MP4 / M4V / MOV / 3GP) files
 * using standard `moov/udta/meta/ilst/©cmt` atoms without re-encoding or copying `mdat`.
 */
@Suppress("MagicNumber", "TooGenericExceptionCaught")
object Mp4MetadataHelper {
    private const val INTERNAL_FREE_PAD_BYTES = 256
    private const val MIN_BOX_SIZE = 8L
    private const val MAX_MOOV_SIZE_BYTES = 32 * 1024 * 1024

    private const val TYPE_FTYP = "ftyp"
    private const val TYPE_MOOV = "moov"
    private const val TYPE_MOOF = "moof"
    private const val TYPE_MVEX = "mvex"
    private const val TYPE_MFRA = "mfra"
    private const val TYPE_SIDX = "sidx"
    private const val TYPE_FREE = "free"
    private const val TYPE_SKIP = "skip"

    fun isIsoBmff(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < IsoBoxUtils.HEADER_SIZE_32) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                isIsoBmff(FileChannelBoxChannel(raf.channel))
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isIsoBmff(channel: SeekableBoxChannel): Boolean {
        val size = channel.size()
        val header = IsoBoxUtils.readBoxHeader(channel, 0L, size)
        return header?.type == TYPE_FTYP
    }

    fun readComment(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                readComment(raf.channel)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun readComment(channel: FileChannel): String? = readComment(FileChannelBoxChannel(channel))

    fun readComment(channel: SeekableBoxChannel): String? {
        val fileSize = channel.size()
        val topBoxes = IsoBoxUtils.scanTopLevelBoxes(channel, fileSize)
        val moov = topBoxes?.takeIf { it.firstOrNull()?.type == TYPE_FTYP }
            ?.firstOrNull { it.type == TYPE_MOOV }
        val validMoov = moov?.takeIf { it.payloadSize in 1..MAX_MOOV_SIZE_BYTES } ?: return null
        val moovBytes = IsoBoxUtils.readRange(channel, validMoov.payloadOffset, validMoov.payloadSize.toInt())
        return Mp4MoovCodec.extractCommentFromMoov(moovBytes)
    }

    fun writeComment(file: File, comment: String?): Boolean {
        if (!file.exists() || !file.isFile) return false
        return RandomAccessFile(file, "rw").use { raf ->
            writeComment(raf.channel, comment)
        }
    }

    fun writeComment(channel: FileChannel, comment: String?): Boolean =
        writeComment(FileChannelBoxChannel(channel), comment)

    fun writeComment(channel: SeekableBoxChannel, comment: String?): Boolean {
        val fileSize = channel.size()
        val topBoxes = requireNotNull(IsoBoxUtils.scanTopLevelBoxes(channel, fileSize)) {
            "Invalid MP4 container"
        }
        require(topBoxes.firstOrNull()?.type == TYPE_FTYP) { "Not an ISOBMFF file" }
        check(topBoxes.none { it.type == TYPE_MOOF || it.type == TYPE_MFRA || it.type == TYPE_SIDX }) {
            "Fragmented MP4 files are not supported"
        }

        val moovIndex = topBoxes.indexOfFirst { it.type == TYPE_MOOV }
        require(moovIndex >= 0) { "Missing moov box" }

        val oldMoov = topBoxes[moovIndex]
        check(oldMoov.payloadSize in 1..MAX_MOOV_SIZE_BYTES) { "Unsupported moov size" }

        val oldMoovPayload = IsoBoxUtils.readRange(channel, oldMoov.payloadOffset, oldMoov.payloadSize.toInt())
        val moovChildren = requireNotNull(Mp4MoovCodec.parseChildBoxes(oldMoovPayload, 0, oldMoovPayload.size)) {
            "Corrupt moov children"
        }
        check(moovChildren.none { it.type == TYPE_MVEX }) { "Fragmented MP4 files are not supported" }

        val normalizedComment = comment?.takeIf { it.isNotBlank() }
        val isMoovLast = moovIndex == topBoxes.lastIndex && oldMoov.endOffset == fileSize
        val availableInPlace = oldMoov.totalSize + Mp4MoovWriter.countAdjacentFreeBytes(topBoxes, moovIndex)

        val compactMoov = Mp4MoovBuilder.buildMoovBox(moovChildren, normalizedComment, internalFreeBytes = 0)
        val remaining = availableInPlace - compactMoov.size.toLong()
        val fitsInPlace = isMoovLast || remaining == 0L || remaining >= MIN_BOX_SIZE

        if (fitsInPlace) {
            Mp4MoovWriter.writeMoovInPlace(channel, oldMoov.offset, compactMoov, availableInPlace, isMoovLast)
        } else {
            val paddedMoov = Mp4MoovBuilder.buildMoovBox(
                moovChildren,
                normalizedComment,
                internalFreeBytes = INTERNAL_FREE_PAD_BYTES
            )
            Mp4MoovWriter.appendMoovAndFreeOld(channel, fileSize, oldMoov.offset, paddedMoov)
        }
        return true
    }
}

@Suppress("MagicNumber")
private object Mp4MoovWriter {
    private const val MIN_BOX_SIZE = 8L
    private const val TYPE_FREE = "free"
    private const val TYPE_SKIP = "skip"

    fun writeMoovInPlace(
        channel: SeekableBoxChannel,
        moovOffset: Long,
        newMoovBytes: ByteArray,
        availableSpace: Long,
        isMoovLast: Boolean
    ) {
        channel.writeAt(moovOffset, newMoovBytes)
        if (isMoovLast) {
            channel.truncate(moovOffset + newMoovBytes.size)
        } else {
            val remaining = availableSpace - newMoovBytes.size
            if (remaining >= MIN_BOX_SIZE) {
                channel.writeAt(moovOffset + newMoovBytes.size, Mp4MoovBuilder.buildFreeBox(remaining.toInt()))
            }
        }
        channel.force()
    }

    fun appendMoovAndFreeOld(
        channel: SeekableBoxChannel,
        fileSize: Long,
        oldMoovOffset: Long,
        newMoovBytes: ByteArray
    ) {
        channel.writeAt(fileSize, newMoovBytes)
        channel.force()

        // Flip old 'moov' 4CC to 'free' only after the new moov is safely flushed at EOF.
        channel.writeAt(oldMoovOffset + 4L, TYPE_FREE.toByteArray(StandardCharsets.ISO_8859_1))
        channel.force()
    }

    fun countAdjacentFreeBytes(topBoxes: List<IsoBoxHeader>, moovIndex: Int): Long {
        var total = 0L
        for (i in (moovIndex + 1) until topBoxes.size) {
            val box = topBoxes[i]
            if (box.type == TYPE_FREE || box.type == TYPE_SKIP) {
                total += box.totalSize
            } else {
                break
            }
        }
        return total
    }
}

@Suppress("MagicNumber")
private object Mp4MoovCodec {
    private const val FULL_BOX_HEADER_SIZE = 4
    private const val DATA_BOX_HEADER_SIZE = 8
    private const val DATA_TYPE_UTF8 = 1
    private const val DATA_TYPE_UTF16_BE = 2
    private const val MIN_BOX_SIZE = 8

    private const val TYPE_MOOV = "moov"
    private const val TYPE_FREE = "free"
    private const val TYPE_UDTA = "udta"
    private const val TYPE_META = "meta"
    private const val TYPE_HDLR = "hdlr"
    private const val TYPE_ILST = "ilst"
    private const val TYPE_DATA = "data"
    private const val TYPE_DESC = "desc"
    private val TYPE_CMT_BYTES = byteArrayOf(0xA9.toByte(), 'c'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte())
    private val TYPE_CMT = String(TYPE_CMT_BYTES, StandardCharsets.ISO_8859_1)

    data class SliceBox(val type: String, val payload: ByteArray)

    fun extractCommentFromMoov(moovPayload: ByteArray): String? {
        val moovChildren = parseChildBoxes(moovPayload, 0, moovPayload.size) ?: return null
        val udta = moovChildren.firstOrNull { it.type == TYPE_UDTA } ?: return null
        val udtaChildren = parseChildBoxes(udta.payload, 0, udta.payload.size) ?: return null
        val meta = udtaChildren.firstOrNull { it.type == TYPE_META } ?: return null
        val metaChildren = parseMetaChildren(meta.payload) ?: return null
        val ilst = metaChildren.firstOrNull { it.type == TYPE_ILST } ?: return null
        val ilstChildren = parseChildBoxes(ilst.payload, 0, ilst.payload.size) ?: return null
        val targetBox = ilstChildren.firstOrNull { it.type == TYPE_CMT }
            ?: ilstChildren.firstOrNull { it.type == TYPE_DESC }
            ?: return null
        return extractTextFromItemBox(targetBox.payload)
    }

    private fun extractTextFromItemBox(itemPayload: ByteArray): String? {
        val itemChildren = parseChildBoxes(itemPayload, 0, itemPayload.size) ?: return null
        val dataBox = itemChildren.firstOrNull { it.type == TYPE_DATA } ?: return null
        if (dataBox.payload.size <= DATA_BOX_HEADER_SIZE) return null

        val typeIndicator = ByteBuffer.wrap(dataBox.payload, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val textBytes = dataBox.payload.copyOfRange(DATA_BOX_HEADER_SIZE, dataBox.payload.size)
        val decoded = when (typeIndicator) {
            DATA_TYPE_UTF16_BE -> String(textBytes, StandardCharsets.UTF_16BE)
            else -> String(textBytes, StandardCharsets.UTF_8)
        }
        return decoded.takeIf { it.isNotBlank() }
    }

    fun parseMetaChildren(metaPayload: ByteArray): List<SliceBox>? {
        if (metaPayload.size < FULL_BOX_HEADER_SIZE) return null
        return parseChildBoxes(metaPayload, FULL_BOX_HEADER_SIZE, metaPayload.size)
            ?: parseChildBoxes(metaPayload, 0, metaPayload.size)
    }

    fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<SliceBox>? {
        val boxes = ArrayList<SliceBox>()
        var pos = start
        while (pos < end) {
            val parsed = readNextSliceBox(data, pos, end) ?: return null
            boxes.add(parsed.first)
            pos = parsed.second
        }
        return boxes
    }

    private fun readNextSliceBox(data: ByteArray, pos: Int, end: Int): Pair<SliceBox, Int>? {
        val headerBase = IsoBoxUtils.HEADER_SIZE_32.toInt()
        if (pos + headerBase > end) return null
        val bb = ByteBuffer.wrap(data, pos, headerBase).order(ByteOrder.BIG_ENDIAN)
        val size32 = bb.int.toLong() and IsoBoxUtils.MAX_32_BIT_SIZE
        val typeBytes = ByteArray(4)
        bb.get(typeBytes)
        val type = String(typeBytes, StandardCharsets.ISO_8859_1)

        val (headerSize, totalSize) = when (size32) {
            1L -> {
                if (pos + IsoBoxUtils.HEADER_SIZE_64.toInt() > end) return null
                val size64 = ByteBuffer.wrap(data, pos + headerBase, 8).order(ByteOrder.BIG_ENDIAN).long
                IsoBoxUtils.HEADER_SIZE_64.toInt() to size64
            }
            0L -> headerBase to (end - pos).toLong()
            else -> headerBase to size32
        }

        if (totalSize < headerSize || pos + totalSize > end) return null
        val payload = data.copyOfRange(pos + headerSize, (pos + totalSize).toInt())
        return SliceBox(type, payload) to (pos + totalSize).toInt()
    }
}

@Suppress("MagicNumber")
private object Mp4MoovBuilder {
    private const val FULL_BOX_HEADER_SIZE = 4
    private const val DATA_BOX_HEADER_SIZE = 8
    private const val DATA_TYPE_UTF8 = 1
    private const val MIN_BOX_SIZE = 8

    private const val TYPE_MOOV = "moov"
    private const val TYPE_FREE = "free"
    private const val TYPE_UDTA = "udta"
    private const val TYPE_META = "meta"
    private const val TYPE_HDLR = "hdlr"
    private const val TYPE_ILST = "ilst"
    private const val TYPE_DATA = "data"
    private const val TYPE_DESC = "desc"
    private val TYPE_CMT_BYTES = byteArrayOf(0xA9.toByte(), 'c'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte())
    private val TYPE_CMT = String(TYPE_CMT_BYTES, StandardCharsets.ISO_8859_1)

    fun buildMoovBox(
        moovChildren: List<Mp4MoovCodec.SliceBox>,
        comment: String?,
        internalFreeBytes: Int
    ): ByteArray {
        val updatedChildren = ArrayList<Mp4MoovCodec.SliceBox>(moovChildren.size + 1)
        var handledUdta = false
        for (child in moovChildren) {
            if (child.type == TYPE_UDTA && !handledUdta) {
                handledUdta = true
                buildUpdatedUdta(child.payload, comment, internalFreeBytes)?.let {
                    updatedChildren.add(Mp4MoovCodec.SliceBox(TYPE_UDTA, it))
                }
            } else {
                updatedChildren.add(child)
            }
        }

        if (!handledUdta && (comment != null || internalFreeBytes > 0)) {
            buildUpdatedUdta(ByteArray(0), comment, internalFreeBytes)?.let {
                updatedChildren.add(Mp4MoovCodec.SliceBox(TYPE_UDTA, it))
            }
        }
        return serializeBox(TYPE_MOOV, serializeBoxes(updatedChildren))
    }

    private fun buildUpdatedUdta(udtaPayload: ByteArray, comment: String?, internalFreeBytes: Int): ByteArray? {
        val existingChildren = if (udtaPayload.isEmpty()) {
            emptyList()
        } else {
            Mp4MoovCodec.parseChildBoxes(udtaPayload, 0, udtaPayload.size) ?: emptyList()
        }

        val updated = ArrayList<Mp4MoovCodec.SliceBox>(existingChildren.size + 2)
        var handledMeta = false
        for (child in existingChildren) {
            if (child.type == TYPE_META && !handledMeta) {
                handledMeta = true
                buildUpdatedMeta(child.payload, comment)?.let { updated.add(Mp4MoovCodec.SliceBox(TYPE_META, it)) }
            } else if (child.type != TYPE_FREE) {
                updated.add(child)
            }
        }

        if (!handledMeta && comment != null) {
            buildUpdatedMeta(ByteArray(0), comment)?.let { updated.add(Mp4MoovCodec.SliceBox(TYPE_META, it)) }
        }
        if (internalFreeBytes >= MIN_BOX_SIZE) {
            updated.add(Mp4MoovCodec.SliceBox(TYPE_FREE, ByteArray(internalFreeBytes - MIN_BOX_SIZE)))
        }
        return if (updated.isEmpty()) null else serializeBoxes(updated)
    }

    private fun buildUpdatedMeta(metaPayload: ByteArray, comment: String?): ByteArray? {
        val existing = if (metaPayload.isEmpty()) {
            emptyList()
        } else {
            Mp4MoovCodec.parseMetaChildren(metaPayload) ?: emptyList()
        }
        val updated = ArrayList<Mp4MoovCodec.SliceBox>(existing.size + 2)
        var handledIlst = false
        for (child in existing) {
            if (child.type == TYPE_ILST && !handledIlst) {
                handledIlst = true
                buildUpdatedIlst(child.payload, comment)?.let { updated.add(Mp4MoovCodec.SliceBox(TYPE_ILST, it)) }
            } else {
                updated.add(child)
            }
        }
        if (!handledIlst && comment != null) {
            buildUpdatedIlst(ByteArray(0), comment)?.let { updated.add(Mp4MoovCodec.SliceBox(TYPE_ILST, it)) }
        }
        if (updated.isEmpty() || updated.all { it.type == TYPE_HDLR }) return null

        val hasHdlr = updated.any { it.type == TYPE_HDLR }
        val finalChildren = ArrayList<Mp4MoovCodec.SliceBox>(updated.size + 1)
        if (!hasHdlr) finalChildren.add(Mp4MoovCodec.SliceBox(TYPE_HDLR, buildMdirHdlrPayload()))
        finalChildren.addAll(updated)

        val out = ByteArrayOutputStream()
        out.write(ByteArray(FULL_BOX_HEADER_SIZE))
        out.write(serializeBoxes(finalChildren))
        return out.toByteArray()
    }

    private fun buildUpdatedIlst(ilstPayload: ByteArray, comment: String?): ByteArray? {
        val existing = if (ilstPayload.isEmpty()) {
            emptyList()
        } else {
            Mp4MoovCodec.parseChildBoxes(ilstPayload, 0, ilstPayload.size) ?: emptyList()
        }
        val updated = existing.filterTo(ArrayList(existing.size + 1)) { child ->
            child.type != TYPE_CMT && !(comment == null && child.type == TYPE_DESC)
        }
        if (comment != null) {
            val dataBox = serializeBox(TYPE_DATA, buildUtf8DataPayload(comment))
            updated.add(Mp4MoovCodec.SliceBox(TYPE_CMT, dataBox))
        }
        return if (updated.isEmpty()) null else serializeBoxes(updated)
    }

    private fun buildUtf8DataPayload(text: String): ByteArray {
        val textBytes = text.toByteArray(StandardCharsets.UTF_8)
        return ByteBuffer.allocate(DATA_BOX_HEADER_SIZE + textBytes.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(DATA_TYPE_UTF8)
            putInt(0)
            put(textBytes)
        }.array()
    }

    private fun buildMdirHdlrPayload(): ByteArray {
        return ByteBuffer.allocate(25).apply {
            putInt(0)
            putInt(0)
            put("mdir".toByteArray(StandardCharsets.ISO_8859_1))
            put("appl".toByteArray(StandardCharsets.ISO_8859_1))
            putLong(0L)
            put(0.toByte())
        }.array()
    }

    fun buildFreeBox(totalSize: Int): ByteArray {
        return serializeBox(TYPE_FREE, ByteArray((totalSize - MIN_BOX_SIZE).coerceAtLeast(0)))
    }

    private fun serializeBoxes(boxes: List<Mp4MoovCodec.SliceBox>): ByteArray {
        val out = ByteArrayOutputStream()
        for (box in boxes) {
            out.write(serializeBox(box.type, box.payload))
        }
        return out.toByteArray()
    }

    private fun serializeBox(type: String, payload: ByteArray): ByteArray {
        val header = IsoBoxUtils.buildBoxHeaderBytes(type, payload.size.toLong())
        val out = ByteArrayOutputStream(header.size + payload.size)
        out.write(header)
        out.write(payload)
        return out.toByteArray()
    }
}
