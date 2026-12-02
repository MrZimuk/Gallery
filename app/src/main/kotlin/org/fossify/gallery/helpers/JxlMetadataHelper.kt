package org.fossify.gallery.helpers

import org.brotli.dec.BrotliInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Reads and writes UTF-8 text notes in JPEG XL (`.jxl`) files using ISO/IEC 18181-2
 * `Exif` boxes (including decompressing `brob`-wrapped `Exif` boxes written by XnConvert/libjxl)
 * and lossless container wrapping for bare `FF 0A` codestreams.
 */
@Suppress("MagicNumber", "TooGenericExceptionCaught")
object JxlMetadataHelper {
    private const val TYPE_JXL_SIG = "JXL "
    private const val TYPE_FTYP = "ftyp"
    private const val TYPE_JXLL = "jxll"
    private const val TYPE_JXLC = "jxlc"

    private val JXL_FTYP_BOX = byteArrayOf(
        0x00, 0x00, 0x00, 0x14,
        'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
        'j'.code.toByte(), 'x'.code.toByte(), 'l'.code.toByte(), ' '.code.toByte(),
        0x00, 0x00, 0x00, 0x00,
        'j'.code.toByte(), 'x'.code.toByte(), 'l'.code.toByte(), ' '.code.toByte()
    )

    fun isJxl(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 2L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                isJxl(FileChannelBoxChannel(raf.channel))
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isJxl(channel: SeekableBoxChannel): Boolean {
        val size = channel.size()
        if (size < 2L) return false
        val head = ByteArray(minOf(size, JxlBoxStreamHelper.JXL_SIGNATURE_BOX.size.toLong()).toInt())
        return channel.readAt(0L, head) >= 2 &&
            (JxlBoxStreamHelper.isBareCodestream(head) || JxlBoxStreamHelper.isContainerSignature(head))
    }

    fun readComment(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                readComment(FileChannelBoxChannel(raf.channel))
            }
        } catch (_: Exception) {
            null
        }
    }

    fun readComment(channel: SeekableBoxChannel): String? {
        val tiffBytes = JxlBoxReader.extractExifTiffBytes(channel) ?: return null
        return JxlTiffExifCodec.readUserComment(tiffBytes)
    }

    fun writeComment(file: File, comment: String?, tempDir: File? = null): Boolean {
        if (!file.exists() || !file.isFile) return false
        return RandomAccessFile(file, "rw").use { raf ->
            writeComment(FileChannelBoxChannel(raf.channel), comment, tempDir ?: file.parentFile)
        }
    }

    fun writeComment(channel: SeekableBoxChannel, comment: String?, tempDir: File? = null): Boolean {
        val fileSize = channel.size()
        if (fileSize < 2L) return false

        val head = ByteArray(minOf(fileSize, JxlBoxStreamHelper.JXL_SIGNATURE_BOX.size.toLong()).toInt())
        channel.readAt(0L, head)
        val normalizedComment = comment?.trimEnd()?.takeIf { it.isNotBlank() }

        require(JxlBoxStreamHelper.isBareCodestream(head) || JxlBoxStreamHelper.isContainerSignature(head)) {
            "Not a valid JXL file"
        }
        return if (JxlBoxStreamHelper.isBareCodestream(head)) {
            writeBareCodestreamComment(channel, fileSize, normalizedComment, tempDir)
        } else {
            writeContainerComment(channel, fileSize, normalizedComment, tempDir)
        }
    }

    private fun writeBareCodestreamComment(
        channel: SeekableBoxChannel,
        fileSize: Long,
        normalizedComment: String?,
        tempDir: File?
    ): Boolean {
        if (normalizedComment == null) return true
        val updatedTiff = JxlTiffExifCodec.updateTiffUserComment(null, normalizedComment)
        if (updatedTiff.isEmpty()) return false
        val exifBox = JxlBoxStreamHelper.buildExifBox(updatedTiff)
        val jxlcHeader = IsoBoxUtils.buildBoxHeaderBytes(TYPE_JXLC, fileSize)
        JxlBoxStreamHelper.writeStreamedOrInMemory(channel, fileSize, tempDir) { out ->
            out.write(JxlBoxStreamHelper.JXL_SIGNATURE_BOX)
            out.write(JXL_FTYP_BOX)
            out.write(exifBox)
            out.write(jxlcHeader)
            JxlBoxStreamHelper.copyChannelRangeToStream(channel, 0L, fileSize, out)
        }
        return true
    }

    private fun writeContainerComment(
        channel: SeekableBoxChannel,
        fileSize: Long,
        normalizedComment: String?,
        tempDir: File?
    ): Boolean {
        val boxes = requireNotNull(IsoBoxUtils.scanTopLevelBoxes(channel, fileSize)) {
            "Corrupt JXL box structure"
        }
        val existingTiff = JxlBoxReader.extractExifFromBoxes(channel, boxes)
        if (existingTiff == null && normalizedComment == null) return true

        val updatedTiff = JxlTiffExifCodec.updateTiffUserComment(existingTiff, normalizedComment)
        val newExifBox = if (updatedTiff.isEmpty()) ByteArray(0) else JxlBoxStreamHelper.buildExifBox(updatedTiff)
        val filteredBoxes = boxes.filterNot { JxlBoxStreamHelper.isExifOrBrobExifBox(channel, it) }
        val insertAfterIndex = filteredBoxes.indexOfLast {
            it.type == TYPE_JXL_SIG || it.type == TYPE_FTYP || it.type == TYPE_JXLL
        }.coerceAtLeast(0)

        JxlBoxStreamHelper.writeStreamedOrInMemory(channel, fileSize + newExifBox.size, tempDir) { out ->
            filteredBoxes.forEachIndexed { index, box ->
                JxlBoxStreamHelper.copyChannelRangeToStream(channel, box.offset, box.totalSize, out)
                if (index == insertAfterIndex && newExifBox.isNotEmpty()) {
                    out.write(newExifBox)
                }
            }
        }
        return true
    }
}

@Suppress("MagicNumber", "TooGenericExceptionCaught")
private object JxlBoxReader {
    private const val EXIF_OFFSET_PREFIX_SIZE = 4
    private const val MAX_METADATA_BOX_BYTES = 16 * 1024 * 1024
    private const val TYPE_EXIF = "Exif"
    private const val TYPE_BROB = "brob"

    fun extractExifTiffBytes(channel: SeekableBoxChannel): ByteArray? {
        val fileSize = channel.size()
        if (fileSize < JxlBoxStreamHelper.JXL_SIGNATURE_BOX.size) return null
        val head = IsoBoxUtils.readRange(channel, 0L, JxlBoxStreamHelper.JXL_SIGNATURE_BOX.size)
        if (!JxlBoxStreamHelper.isContainerSignature(head)) return null
        val boxes = IsoBoxUtils.scanTopLevelBoxes(channel, fileSize) ?: return null
        return extractExifFromBoxes(channel, boxes)
    }

    fun extractExifFromBoxes(channel: SeekableBoxChannel, boxes: List<IsoBoxHeader>): ByteArray? {
        return boxes.firstNotNullOfOrNull { box ->
            when {
                box.type == TYPE_EXIF &&
                    box.payloadSize in (EXIF_OFFSET_PREFIX_SIZE + 8L)..MAX_METADATA_BOX_BYTES -> {
                    val payload = IsoBoxUtils.readRange(channel, box.payloadOffset, box.payloadSize.toInt())
                    JxlBoxStreamHelper.stripExifOffsetPrefix(payload)
                }
                box.type == TYPE_BROB && box.payloadSize in 12L..MAX_METADATA_BOX_BYTES -> {
                    extractExifFromBrob(channel, box)
                }
                else -> null
            }
        }
    }

    private fun extractExifFromBrob(channel: SeekableBoxChannel, box: IsoBoxHeader): ByteArray? {
        val innerType = String(IsoBoxUtils.readRange(channel, box.payloadOffset, 4), StandardCharsets.ISO_8859_1)
        if (innerType != TYPE_EXIF) return null
        val compressed = IsoBoxUtils.readRange(channel, box.payloadOffset + 4L, (box.payloadSize - 4L).toInt())
        val decompressed = try {
            BrotliInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        } catch (_: Exception) {
            null
        } ?: return null
        return JxlBoxStreamHelper.stripExifOffsetPrefix(decompressed)
    }
}

@Suppress("MagicNumber")
private object JxlBoxStreamHelper {
    private const val EXIF_OFFSET_PREFIX_SIZE = 4
    private const val STREAM_BUFFER_SIZE = 65536
    private const val IN_MEMORY_REWRITE_LIMIT = 4L * 1024L * 1024L
    private const val TYPE_EXIF = "Exif"
    private const val TYPE_BROB = "brob"

    val JXL_SIGNATURE_BOX = byteArrayOf(
        0x00, 0x00, 0x00, 0x0C,
        'J'.code.toByte(), 'X'.code.toByte(), 'L'.code.toByte(), ' '.code.toByte(),
        0x0D, 0x0A, 0x87.toByte(), 0x0A
    )

    fun isBareCodestream(head: ByteArray): Boolean {
        return head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0x0A.toByte()
    }

    fun isContainerSignature(head: ByteArray): Boolean {
        return head.size >= JXL_SIGNATURE_BOX.size &&
            JXL_SIGNATURE_BOX.indices.all { head[it] == JXL_SIGNATURE_BOX[it] }
    }

    fun stripExifOffsetPrefix(payload: ByteArray): ByteArray? {
        if (payload.size <= EXIF_OFFSET_PREFIX_SIZE) return null
        val tiffOffset = ByteBuffer.wrap(payload, 0, EXIF_OFFSET_PREFIX_SIZE)
            .order(ByteOrder.BIG_ENDIAN).int.toLong() and IsoBoxUtils.MAX_32_BIT_SIZE
        val start = EXIF_OFFSET_PREFIX_SIZE + tiffOffset.toInt()
        return if (start in EXIF_OFFSET_PREFIX_SIZE until payload.size) {
            payload.copyOfRange(start, payload.size)
        } else {
            null
        }
    }

    fun isExifOrBrobExifBox(channel: SeekableBoxChannel, box: IsoBoxHeader): Boolean {
        if (box.type == TYPE_EXIF) return true
        if (box.type != TYPE_BROB || box.payloadSize < 4L) return false
        val innerType = String(IsoBoxUtils.readRange(channel, box.payloadOffset, 4), StandardCharsets.ISO_8859_1)
        return innerType == TYPE_EXIF
    }

    fun buildExifBox(tiffBytes: ByteArray): ByteArray {
        val header = IsoBoxUtils.buildBoxHeaderBytes(TYPE_EXIF, EXIF_OFFSET_PREFIX_SIZE.toLong() + tiffBytes.size)
        val out = ByteArrayOutputStream(header.size + EXIF_OFFSET_PREFIX_SIZE + tiffBytes.size)
        out.write(header)
        out.write(ByteArray(EXIF_OFFSET_PREFIX_SIZE))
        out.write(tiffBytes)
        return out.toByteArray()
    }

    fun writeStreamedOrInMemory(
        channel: SeekableBoxChannel,
        estimatedSize: Long,
        tempDir: File?,
        producer: (OutputStream) -> Unit
    ) {
        if (estimatedSize <= IN_MEMORY_REWRITE_LIMIT) {
            val out = ByteArrayOutputStream(estimatedSize.toInt().coerceAtLeast(256))
            producer(out)
            val result = out.toByteArray()
            channel.writeAt(0L, result)
            channel.truncate(result.size.toLong())
            channel.force()
            return
        }

        val tmpFile = File.createTempFile("jxl_meta_", ".jxl", tempDir)
        try {
            FileOutputStream(tmpFile).use(producer)
            copyFileToChannel(tmpFile, channel)
        } finally {
            tmpFile.delete()
        }
    }

    fun copyChannelRangeToStream(
        channel: SeekableBoxChannel,
        startOffset: Long,
        length: Long,
        out: OutputStream
    ) {
        var remaining = length
        var offset = startOffset
        val buf = ByteArray(STREAM_BUFFER_SIZE)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val slice = if (toRead == buf.size) buf else ByteArray(toRead)
            val read = channel.readAt(offset, slice)
            if (read <= 0) break
            out.write(slice, 0, read)
            offset += read
            remaining -= read
        }
    }

    private fun copyFileToChannel(source: File, channel: SeekableBoxChannel) {
        val newLength = source.length()
        FileInputStream(source).use { fis ->
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            var offset = 0L
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                val chunk = if (read == buf.size) buf else buf.copyOfRange(0, read)
                channel.writeAt(offset, chunk)
                offset += read
            }
        }
        channel.truncate(newLength)
        channel.force()
    }
}

@Suppress("MagicNumber", "ReturnCount")
internal object JxlTiffExifCodec {
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_USER_COMMENT = 0x9286
    private const val TYPE_LONG = 4
    private const val TYPE_UNDEFINED = 7
    private const val ENTRY_SIZE = 12
    private const val HEADER_SIZE = 8
    private const val CHARSET_PREFIX_LEN = 8

    private val ASCII_PREFIX = byteArrayOf(
        'A'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 'I'.code.toByte(), 'I'.code.toByte(), 0, 0, 0
    )
    private val UNICODE_PREFIX = byteArrayOf(
        'U'.code.toByte(), 'N'.code.toByte(), 'I'.code.toByte(), 'C'.code.toByte(),
        'O'.code.toByte(), 'D'.code.toByte(), 'E'.code.toByte(), 0
    )
    private val ZERO_PREFIX = ByteArray(CHARSET_PREFIX_LEN)

    fun readUserComment(tiffBytes: ByteArray): String? {
        val header = TiffBinaryUtils.parseHeader(tiffBytes) ?: return null
        val ifd0 = TiffBinaryUtils.readIfd(tiffBytes, header.ifd0Offset, header.order) ?: return null
        val exifPtrEntry = ifd0.entries.firstOrNull { it.tag == TAG_EXIF_IFD } ?: return null
        val exifIfdOffset = TiffBinaryUtils.readPointerValue(tiffBytes, exifPtrEntry.offsetInFile, header.order)
            ?: return null
        val exifIfd = TiffBinaryUtils.readIfd(tiffBytes, exifIfdOffset, header.order) ?: return null
        val commentEntry = exifIfd.entries.firstOrNull { it.tag == TAG_USER_COMMENT } ?: return null
        val payload = TiffBinaryUtils.readEntryPayload(tiffBytes, commentEntry.offsetInFile, header.order)
            ?: return null
        return decodeUserComment(payload, header.order)
    }

    fun updateTiffUserComment(existingTiff: ByteArray?, comment: String?): ByteArray {
        val normalized = comment?.takeIf { it.isNotBlank() }
        if (normalized == null) {
            return stripUserComment(existingTiff)
        }
        val header = existingTiff?.let(TiffBinaryUtils::parseHeader)
        if (existingTiff == null || header == null) {
            return buildMinimalTiff(normalized)
        }
        val ifd0 = TiffBinaryUtils.readIfd(existingTiff, header.ifd0Offset, header.order)
            ?: return buildMinimalTiff(normalized)
        return insertOrReplaceUserComment(existingTiff, header, ifd0, normalized)
    }

    private fun stripUserComment(existingTiff: ByteArray?): ByteArray {
        val header = existingTiff?.let(TiffBinaryUtils::parseHeader) ?: return ByteArray(0)
        val ifd0 = TiffBinaryUtils.readIfd(existingTiff, header.ifd0Offset, header.order) ?: return existingTiff
        val exifPtr = ifd0.entries.firstOrNull { it.tag == TAG_EXIF_IFD } ?: return existingTiff
        val exifOffset = TiffBinaryUtils.readPointerValue(existingTiff, exifPtr.offsetInFile, header.order)
            ?: return existingTiff
        val exifIfd = TiffBinaryUtils.readIfd(existingTiff, exifOffset, header.order) ?: return existingTiff
        if (exifIfd.entries.none { it.tag == TAG_USER_COMMENT }) return existingTiff

        val remainingExif = exifIfd.entries.filterNot { it.tag == TAG_USER_COMMENT }
        if (remainingExif.isEmpty() && exifIfd.nextIfdOffset == 0) {
            val remainingIfd0 = ifd0.entries.filterNot { it.tag == TAG_EXIF_IFD }
            if (remainingIfd0.isEmpty() && ifd0.nextIfdOffset == 0) {
                return ByteArray(0)
            }
            val newIfd0Offset = existingTiff.size
            val out = ByteArrayOutputStream(existingTiff.size + 64)
            out.write(existingTiff)
            out.write(TiffBinaryUtils.serializeIfd(remainingIfd0.map { it.rawBytes }, ifd0.nextIfdOffset, header.order))
            val result = out.toByteArray()
            TiffBinaryUtils.writeUInt32(result, 4, newIfd0Offset.toLong(), header.order)
            return result
        }

        val newExifOffset = existingTiff.size
        val out = ByteArrayOutputStream(existingTiff.size + 64)
        out.write(existingTiff)
        out.write(TiffBinaryUtils.serializeIfd(remainingExif.map { it.rawBytes }, exifIfd.nextIfdOffset, header.order))
        val result = out.toByteArray()
        TiffBinaryUtils.writeUInt32(result, exifPtr.offsetInFile + HEADER_SIZE, newExifOffset.toLong(), header.order)
        return result
    }

    private fun insertOrReplaceUserComment(
        existingTiff: ByteArray,
        header: TiffHeader,
        ifd0: TiffIfd,
        comment: String
    ): ByteArray {
        val encoded = encodeUserComment(comment, header.order)
        val exifPtr = ifd0.entries.firstOrNull { it.tag == TAG_EXIF_IFD }
        val existingExif = exifPtr?.let { ptr ->
            TiffBinaryUtils.readPointerValue(existingTiff, ptr.offsetInFile, header.order)?.let { offset ->
                TiffBinaryUtils.readIfd(existingTiff, offset, header.order)
            }
        }

        return if (exifPtr != null && existingExif != null) {
            appendUpdatedExifIfd(existingTiff, header, exifPtr, existingExif, encoded)
        } else {
            appendIfd0AndExifIfd(existingTiff, header, ifd0, encoded)
        }
    }

    private fun appendUpdatedExifIfd(
        existingTiff: ByteArray,
        header: TiffHeader,
        exifPtr: TiffEntry,
        existingExif: TiffIfd,
        encodedComment: ByteArray
    ): ByteArray {
        val filtered = existingExif.entries.filterNot { it.tag == TAG_USER_COMMENT }
        val newExifOffset = existingTiff.size
        val ifdSize = 2 + (filtered.size + 1) * ENTRY_SIZE + 4
        val dataOffset = newExifOffset + ifdSize
        val commentRawEntry = TiffBinaryUtils.buildEntry(
            tag = TAG_USER_COMMENT,
            type = TYPE_UNDEFINED,
            count = encodedComment.size,
            valueOrOffset = if (encodedComment.size <= 4) 0 else dataOffset,
            inlineBytes = if (encodedComment.size <= 4) encodedComment else null,
            order = header.order
        )
        val sortedEntries = (filtered.map { it.tag to it.rawBytes } + (TAG_USER_COMMENT to commentRawEntry))
            .sortedBy { it.first }
            .map { it.second }

        val out = ByteArrayOutputStream(existingTiff.size + ifdSize + encodedComment.size)
        out.write(existingTiff)
        out.write(TiffBinaryUtils.serializeIfd(sortedEntries, existingExif.nextIfdOffset, header.order))
        if (encodedComment.size > 4) out.write(encodedComment)
        val result = out.toByteArray()
        TiffBinaryUtils.writeUInt32(result, exifPtr.offsetInFile + HEADER_SIZE, newExifOffset.toLong(), header.order)
        return result
    }

    private fun appendIfd0AndExifIfd(
        existingTiff: ByteArray,
        header: TiffHeader,
        ifd0: TiffIfd,
        encodedComment: ByteArray
    ): ByteArray {
        val filteredIfd0 = ifd0.entries.filterNot { it.tag == TAG_EXIF_IFD }
        val newIfd0Offset = existingTiff.size
        val ifd0Size = 2 + (filteredIfd0.size + 1) * ENTRY_SIZE + 4
        val newExifOffset = newIfd0Offset + ifd0Size
        val exifIfdSize = 2 + ENTRY_SIZE + 4
        val dataOffset = newExifOffset + exifIfdSize

        val exifPtrEntry = TiffBinaryUtils.buildEntry(
            tag = TAG_EXIF_IFD,
            type = TYPE_LONG,
            count = 1,
            valueOrOffset = newExifOffset,
            inlineBytes = null,
            order = header.order
        )
        val sortedIfd0 = (filteredIfd0.map { it.tag to it.rawBytes } + (TAG_EXIF_IFD to exifPtrEntry))
            .sortedBy { it.first }
            .map { it.second }
        val commentEntry = TiffBinaryUtils.buildEntry(
            tag = TAG_USER_COMMENT,
            type = TYPE_UNDEFINED,
            count = encodedComment.size,
            valueOrOffset = if (encodedComment.size <= 4) 0 else dataOffset,
            inlineBytes = if (encodedComment.size <= 4) encodedComment else null,
            order = header.order
        )

        val out = ByteArrayOutputStream(existingTiff.size + ifd0Size + exifIfdSize + encodedComment.size)
        out.write(existingTiff)
        out.write(TiffBinaryUtils.serializeIfd(sortedIfd0, ifd0.nextIfdOffset, header.order))
        out.write(TiffBinaryUtils.serializeIfd(listOf(commentEntry), 0, header.order))
        if (encodedComment.size > 4) out.write(encodedComment)
        val result = out.toByteArray()
        TiffBinaryUtils.writeUInt32(result, 4, newIfd0Offset.toLong(), header.order)
        return result
    }

    private fun buildMinimalTiff(comment: String): ByteArray {
        val order = ByteOrder.LITTLE_ENDIAN
        val encoded = encodeUserComment(comment, order)
        val ifd0Offset = HEADER_SIZE
        val ifd0Size = 2 + ENTRY_SIZE + 4
        val exifIfdOffset = ifd0Offset + ifd0Size
        val exifIfdSize = 2 + ENTRY_SIZE + 4
        val dataOffset = exifIfdOffset + exifIfdSize

        val exifPtrEntry = TiffBinaryUtils.buildEntry(TAG_EXIF_IFD, TYPE_LONG, 1, exifIfdOffset, null, order)
        val commentEntry = TiffBinaryUtils.buildEntry(
            tag = TAG_USER_COMMENT,
            type = TYPE_UNDEFINED,
            count = encoded.size,
            valueOrOffset = if (encoded.size <= 4) 0 else dataOffset,
            inlineBytes = if (encoded.size <= 4) encoded else null,
            order = order
        )

        val out = ByteArrayOutputStream(dataOffset + encoded.size)
        out.write(TiffBinaryUtils.buildHeader(order, ifd0Offset))
        out.write(TiffBinaryUtils.serializeIfd(listOf(exifPtrEntry), 0, order))
        out.write(TiffBinaryUtils.serializeIfd(listOf(commentEntry), 0, order))
        if (encoded.size > 4) out.write(encoded)
        return out.toByteArray()
    }

    private fun encodeUserComment(comment: String, order: ByteOrder): ByteArray {
        val isPureAscii = comment.all { it.code in 0x00..0x7F }
        return if (isPureAscii) {
            ASCII_PREFIX + comment.toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0)
        } else {
            val charset = if (order == ByteOrder.LITTLE_ENDIAN) {
                StandardCharsets.UTF_16LE
            } else {
                StandardCharsets.UTF_16BE
            }
            UNICODE_PREFIX + comment.toByteArray(charset)
        }
    }

    private fun decodeUserComment(payload: ByteArray, order: ByteOrder): String? {
        if (payload.isEmpty()) return null
        val startsWith = { prefix: ByteArray ->
            payload.size >= prefix.size && prefix.indices.all { payload[it] == prefix[it] }
        }
        if (startsWith(UNICODE_PREFIX)) {
            return decodeUnicodePayload(payload, order).takeIf { it.isNotBlank() }
        }
        val textStart = when {
            startsWith(ASCII_PREFIX) || startsWith(ZERO_PREFIX) -> CHARSET_PREFIX_LEN
            else -> 0
        }
        var end = textStart
        while (end < payload.size && payload[end] != 0.toByte()) {
            end++
        }
        return String(payload, textStart, end - textStart, StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
    }

    private fun decodeUnicodePayload(payload: ByteArray, order: ByteOrder): String {
        var start = CHARSET_PREFIX_LEN
        val remaining = payload.size - start
        val charset = when {
            remaining >= 2 && payload[start] == 0xFE.toByte() && payload[start + 1] == 0xFF.toByte() -> {
                start += 2
                StandardCharsets.UTF_16BE
            }
            remaining >= 2 && payload[start] == 0xFF.toByte() && payload[start + 1] == 0xFE.toByte() -> {
                start += 2
                StandardCharsets.UTF_16LE
            }
            order == ByteOrder.LITTLE_ENDIAN -> StandardCharsets.UTF_16LE
            else -> StandardCharsets.UTF_16BE
        }
        val evenLen = ((payload.size - start) / 2) * 2
        if (evenLen <= 0) return ""
        return String(payload, start, evenLen, charset).trimEnd('\u0000')
    }
}

private data class TiffHeader(val order: ByteOrder, val ifd0Offset: Int)
private data class TiffEntry(val tag: Int, val offsetInFile: Int, val rawBytes: ByteArray)
private data class TiffIfd(val entries: List<TiffEntry>, val nextIfdOffset: Int)

@Suppress("MagicNumber", "ReturnCount")
private object TiffBinaryUtils {
    private const val TIFF_MAGIC = 0x002A
    private const val HEADER_SIZE = 8
    private const val ENTRY_SIZE = 12
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private val TYPE_UNIT_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

    fun parseHeader(data: ByteArray): TiffHeader? {
        if (data.size < HEADER_SIZE) return null
        val order = when {
            data[0] == 'I'.code.toByte() && data[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            data[0] == 'M'.code.toByte() && data[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        if (readUInt16(data, 2, order) != TIFF_MAGIC) return null
        val ifd0Offset = readUInt32(data, 4, order)
        if (ifd0Offset < HEADER_SIZE || ifd0Offset >= data.size) return null
        return TiffHeader(order, ifd0Offset.toInt())
    }

    fun readIfd(data: ByteArray, offset: Int, order: ByteOrder): TiffIfd? {
        if (offset < HEADER_SIZE || offset + 2 > data.size) return null
        val count = readUInt16(data, offset, order)
        val tableEnd = offset.toLong() + 2L + count.toLong() * ENTRY_SIZE.toLong() + 4L
        if (tableEnd > data.size.toLong()) return null

        val entries = ArrayList<TiffEntry>(count)
        for (i in 0 until count) {
            val entryOffset = offset + 2 + i * ENTRY_SIZE
            val tag = readUInt16(data, entryOffset, order)
            val raw = data.copyOfRange(entryOffset, entryOffset + ENTRY_SIZE)
            entries.add(TiffEntry(tag, entryOffset, raw))
        }
        val nextOffset = readUInt32(data, offset + 2 + count * ENTRY_SIZE, order).toInt()
        return TiffIfd(entries, nextOffset)
    }

    fun readPointerValue(data: ByteArray, entryOffset: Int, order: ByteOrder): Int? {
        val type = readUInt16(data, entryOffset + 2, order)
        val count = readUInt32(data, entryOffset + 4, order)
        if (count != 1L) return null
        val value = when (type) {
            TYPE_SHORT -> readUInt16(data, entryOffset + HEADER_SIZE, order).toLong()
            TYPE_LONG -> readUInt32(data, entryOffset + HEADER_SIZE, order)
            else -> return null
        }
        return if (value in HEADER_SIZE until data.size) value.toInt() else null
    }

    fun readEntryPayload(data: ByteArray, entryOffset: Int, order: ByteOrder): ByteArray? {
        val type = readUInt16(data, entryOffset + 2, order)
        val count = readUInt32(data, entryOffset + 4, order)
        val unitSize = TYPE_UNIT_SIZES.getOrElse(type) { 0 }
        if (unitSize == 0) return null
        val byteLenLong = count * unitSize.toLong()
        if (byteLenLong <= 0L || byteLenLong > data.size.toLong()) return null
        val byteLen = byteLenLong.toInt()
        return if (byteLen <= 4) {
            data.copyOfRange(entryOffset + HEADER_SIZE, entryOffset + HEADER_SIZE + byteLen)
        } else {
            val valueOffset = readUInt32(data, entryOffset + HEADER_SIZE, order)
            if (valueOffset < 0L || valueOffset + byteLen > data.size.toLong()) return null
            data.copyOfRange(valueOffset.toInt(), valueOffset.toInt() + byteLen)
        }
    }

    fun buildHeader(order: ByteOrder, ifd0Offset: Int): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(order)
        val endianByte = if (order == ByteOrder.LITTLE_ENDIAN) 'I'.code.toByte() else 'M'.code.toByte()
        buf.put(endianByte).put(endianByte).putShort(TIFF_MAGIC.toShort()).putInt(ifd0Offset)
        return buf.array()
    }

    fun buildEntry(
        tag: Int,
        type: Int,
        count: Int,
        valueOrOffset: Int,
        inlineBytes: ByteArray?,
        order: ByteOrder
    ): ByteArray {
        val buf = ByteBuffer.allocate(ENTRY_SIZE).order(order)
        buf.putShort(tag.toShort())
        buf.putShort(type.toShort())
        buf.putInt(count)
        if (inlineBytes != null) {
            val padded = ByteArray(4)
            inlineBytes.copyInto(padded, endIndex = inlineBytes.size.coerceAtMost(4))
            buf.put(padded)
        } else {
            buf.putInt(valueOrOffset)
        }
        return buf.array()
    }

    fun serializeIfd(rawEntries: List<ByteArray>, nextIfdOffset: Int, order: ByteOrder): ByteArray {
        val buf = ByteBuffer.allocate(2 + rawEntries.size * ENTRY_SIZE + 4).order(order)
        buf.putShort(rawEntries.size.toShort())
        rawEntries.forEach { buf.put(it) }
        buf.putInt(nextIfdOffset)
        return buf.array()
    }

    fun writeUInt32(data: ByteArray, offset: Int, value: Long, order: ByteOrder) {
        ByteBuffer.wrap(data, offset, 4).order(order).putInt(value.toInt())
    }

    private fun readUInt16(data: ByteArray, offset: Int, order: ByteOrder): Int {
        return ByteBuffer.wrap(data, offset, 2).order(order).short.toInt() and 0xFFFF
    }

    private fun readUInt32(data: ByteArray, offset: Int, order: ByteOrder): Long {
        return ByteBuffer.wrap(data, offset, 4).order(order).int.toLong() and 0xFFFF_FFFFL
    }
}
