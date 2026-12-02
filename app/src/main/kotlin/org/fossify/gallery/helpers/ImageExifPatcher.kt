package org.fossify.gallery.helpers

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

/**
 * Lossless pure-Kotlin EXIF TIFF extractor & patcher for JPEG (`APP1`), PNG (`eXIf`),
 * and WebP (`EXIF`) containers so `UserComment` preserves multi-line `\n` and full Unicode.
 */
@Suppress("MagicNumber", "ReturnCount")
internal object ImageExifPatcher {
    private const val HEADER_PEEK_SIZE = 12
    private const val MAX_EXIF_BYTES = 16 * 1024 * 1024

    fun readUserComment(bytes: ByteArray): String? {
        val tiff = extractTiffFromBytes(bytes) ?: return null
        return JxlTiffExifCodec.readUserComment(tiff)
    }

    fun readUserComment(input: InputStream): String? {
        val tiff = extractTiffFromStream(input) ?: return null
        return JxlTiffExifCodec.readUserComment(tiff)
    }

    fun patchComment(bytes: ByteArray, comment: String?): ByteArray? {
        val normalized = comment?.takeIf { it.isNotBlank() }
        return when {
            JpegExifCodec.matches(bytes) -> JpegExifCodec.patch(bytes, normalized)
            PngExifCodec.matches(bytes) -> PngExifCodec.patch(bytes, normalized)
            WebpExifCodec.matches(bytes) -> WebpExifCodec.patch(bytes, normalized)
            else -> null
        }
    }

    fun needsWebpExifBootstrap(bytes: ByteArray, comment: String?): Boolean {
        val normalized = comment?.takeIf { it.isNotBlank() } ?: return false
        if (!WebpExifCodec.matches(bytes)) return false
        return normalized.isNotEmpty() && !WebpExifCodec.hasExifChunk(bytes)
    }

    fun extractTiffFromBytes(bytes: ByteArray): ByteArray? {
        return when {
            JpegExifCodec.matches(bytes) -> JpegExifCodec.extractTiff(bytes)
            PngExifCodec.matches(bytes) -> PngExifCodec.extractTiff(bytes)
            WebpExifCodec.matches(bytes) -> WebpExifCodec.extractTiff(bytes)
            else -> null
        }
    }

    private fun extractTiffFromStream(input: InputStream): ByteArray? {
        val head = ByteArray(HEADER_PEEK_SIZE)
        val firstRead = readExact(input, head, 0, 2)
        if (firstRead < 2) return null
        if (head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()) {
            return JpegExifCodec.extractTiffFromStream(input)
        }
        if (readExact(input, head, 2, HEADER_PEEK_SIZE - 2) < HEADER_PEEK_SIZE - 2) return null
        return when {
            PngExifCodec.matches(head) -> {
                val pushBack = head.copyOfRange(8, HEADER_PEEK_SIZE)
                PngExifCodec.extractTiffFromStream(pushBack, input)
            }
            WebpExifCodec.matches(head) -> WebpExifCodec.extractTiffFromStream(input)
            else -> null
        }
    }

    internal fun readExact(input: InputStream, dst: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val read = input.read(dst, offset + total, len - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    internal fun skipFully(input: InputStream, count: Long): Boolean {
        var remaining = count
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(scratch, 0, remaining.coerceAtMost(scratch.size.toLong()).toInt())
                if (read < 0) return false
                remaining -= read
            }
        }
        return true
    }

    internal fun readCappedBytes(input: InputStream, len: Int): ByteArray? {
        if (len < 0 || len > MAX_EXIF_BYTES) return null
        val out = ByteArray(len)
        return if (readExact(input, out, 0, len) == len) out else null
    }

    internal fun isStandaloneJpegMarker(marker: Int): Boolean =
        marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xD8
}

@Suppress("MagicNumber", "ReturnCount")
private object JpegExifCodec {
    private val EXIF_APP1_ID = "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII)
    private const val MAX_SEGMENT_PAYLOAD = 0xFFFF

    fun matches(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    fun extractTiff(bytes: ByteArray): ByteArray? {
        val loc = findExifSegment(bytes) ?: return null
        return bytes.copyOfRange(loc.tiffStart, loc.end)
    }

    fun extractTiffFromStream(input: InputStream): ByteArray? {
        var found: ByteArray? = null
        var running = true
        while (running) {
            val marker = nextMarker(input)
            if (marker == null || marker == 0xDA || marker == 0xD9) {
                running = false
            } else if (!ImageExifPatcher.isStandaloneJpegMarker(marker)) {
                val payloadLen = readSegmentPayloadLength(input)
                if (payloadLen == null) {
                    running = false
                } else {
                    val result = handleStreamSegment(input, marker, payloadLen)
                    found = result.first
                    running = result.second
                }
            }
        }
        return found
    }

    private fun readSegmentPayloadLength(input: InputStream): Int? {
        val lenBytes = ByteArray(2)
        if (ImageExifPatcher.readExact(input, lenBytes, 0, 2) < 2) return null
        val segLen = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
        return if (segLen >= 2) segLen - 2 else null
    }

    private fun handleStreamSegment(input: InputStream, marker: Int, payloadLen: Int): Pair<ByteArray?, Boolean> {
        if (marker == 0xE1 && payloadLen > EXIF_APP1_ID.size) {
            val idBuf = ByteArray(EXIF_APP1_ID.size)
            if (ImageExifPatcher.readExact(input, idBuf, 0, idBuf.size) < idBuf.size) return null to false
            val remLen = payloadLen - idBuf.size
            if (idBuf.contentEquals(EXIF_APP1_ID)) {
                return ImageExifPatcher.readCappedBytes(input, remLen) to false
            }
            return null to ImageExifPatcher.skipFully(input, remLen.toLong())
        }
        return null to ImageExifPatcher.skipFully(input, payloadLen.toLong())
    }

    fun patch(bytes: ByteArray, normalizedComment: String?): ByteArray? {
        val loc = findExifSegment(bytes)
        val existingTiff = loc?.let { bytes.copyOfRange(it.tiffStart, it.end) }
        val updatedTiff = JxlTiffExifCodec.updateTiffUserComment(existingTiff, normalizedComment)
        if (updatedTiff.isEmpty()) {
            if (loc == null) return bytes
            return bytes.copyOfRange(0, loc.start) + bytes.copyOfRange(loc.end, bytes.size)
        }
        val segmentLength = 2 + EXIF_APP1_ID.size + updatedTiff.size
        if (segmentLength > MAX_SEGMENT_PAYLOAD) return null

        val segment = ByteArrayOutputStream(2 + segmentLength)
        segment.write(0xFF)
        segment.write(0xE1)
        segment.write((segmentLength ushr 8) and 0xFF)
        segment.write(segmentLength and 0xFF)
        segment.write(EXIF_APP1_ID)
        segment.write(updatedTiff)
        val segmentBytes = segment.toByteArray()

        return if (loc != null) {
            bytes.copyOfRange(0, loc.start) + segmentBytes + bytes.copyOfRange(loc.end, bytes.size)
        } else {
            val insertOffset = findInsertOffset(bytes)
            bytes.copyOfRange(0, insertOffset) + segmentBytes + bytes.copyOfRange(insertOffset, bytes.size)
        }
    }

    private fun nextMarker(input: InputStream): Int? {
        var b = input.read()
        while (b != 0xFF) {
            if (b < 0) return null
            b = input.read()
        }
        var marker = input.read()
        while (marker == 0xFF) {
            marker = input.read()
        }
        return if (marker >= 0) marker else null
    }

    private fun findInsertOffset(bytes: ByteArray): Int {
        if (bytes.size >= 6 && bytes[2] == 0xFF.toByte() && bytes[3] == 0xE0.toByte()) {
            val app0Len = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)
            val app0End = 4 + app0Len
            if (app0Len >= 2 && app0End <= bytes.size) return app0End
        }
        return 2
    }

    private data class SegmentLoc(val start: Int, val tiffStart: Int, val end: Int)

    private fun findExifSegment(bytes: ByteArray): SegmentLoc? {
        var pos = 2
        var found: SegmentLoc? = null
        while (found == null && pos + 2 <= bytes.size) {
            if (bytes[pos] != 0xFF.toByte()) {
                pos++
            } else {
                val step = readMarkerStep(bytes, pos)
                found = step.first
                pos = step.second
            }
        }
        return found
    }

    private fun readMarkerStep(bytes: ByteArray, markerPos: Int): Pair<SegmentLoc?, Int> {
        var pos = markerPos
        while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
        if (pos >= bytes.size) return null to bytes.size
        val marker = bytes[pos].toInt() and 0xFF
        pos++
        if (marker == 0xDA || marker == 0xD9) return null to bytes.size
        if (ImageExifPatcher.isStandaloneJpegMarker(marker)) return null to pos
        if (pos + 2 > bytes.size) return null to bytes.size

        val len = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
        val end = pos + len
        if (len < 2 || end > bytes.size) return null to bytes.size
        val payloadStart = pos + 2
        val hasExifPrefix = len - 2 > EXIF_APP1_ID.size &&
            EXIF_APP1_ID.indices.all { bytes[payloadStart + it] == EXIF_APP1_ID[it] }
        val match = if (marker == 0xE1 && hasExifPrefix) {
            SegmentLoc(markerPos, payloadStart + EXIF_APP1_ID.size, end)
        } else {
            null
        }
        return match to end
    }
}

@Suppress("MagicNumber", "ReturnCount")
private object PngExifCodec {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val TYPE_EXIF = "eXIf"
    private const val TYPE_IDAT = "IDAT"
    private const val TYPE_IEND = "IEND"

    fun matches(bytes: ByteArray): Boolean =
        bytes.size >= SIGNATURE.size && SIGNATURE.indices.all { bytes[it] == SIGNATURE[it] }

    fun extractTiff(bytes: ByteArray): ByteArray? {
        val scan = scanChunks(bytes) ?: return null
        return scan.exifLoc?.let { bytes.copyOfRange(it.payloadStart, it.payloadEnd) }
    }

    fun extractTiffFromStream(pushedHeaderBytes: ByteArray, input: InputStream): ByteArray? {
        var pending = pushedHeaderBytes
        while (true) {
            val header = ByteArray(8)
            val fromPending = pending.size.coerceAtMost(8)
            pending.copyInto(header, endIndex = fromPending)
            pending = if (fromPending < pending.size) pending.copyOfRange(fromPending, pending.size) else ByteArray(0)
            val remaining = 8 - fromPending
            if (fromPending < 8 && ImageExifPatcher.readExact(input, header, fromPending, remaining) < remaining) {
                return null
            }
            val dataLen = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.BIG_ENDIAN).int
            val type = String(header, 4, 4, StandardCharsets.US_ASCII)
            if (dataLen < 0) return null
            if (type == TYPE_EXIF) {
                return ImageExifPatcher.readCappedBytes(input, dataLen)
            }
            if (type == TYPE_IEND) return null
            if (!ImageExifPatcher.skipFully(input, dataLen.toLong() + 4L)) return null
        }
    }

    fun patch(bytes: ByteArray, normalizedComment: String?): ByteArray? {
        val scan = scanChunks(bytes) ?: return null
        val existingTiff = scan.exifLoc?.let { bytes.copyOfRange(it.payloadStart, it.payloadEnd) }
        val updatedTiff = JxlTiffExifCodec.updateTiffUserComment(existingTiff, normalizedComment)
        val newChunk = if (updatedTiff.isEmpty()) ByteArray(0) else buildExifChunk(updatedTiff)

        return if (scan.exifLoc != null) {
            bytes.copyOfRange(0, scan.exifLoc.start) + newChunk + bytes.copyOfRange(scan.exifLoc.end, bytes.size)
        } else if (newChunk.isNotEmpty() && scan.insertOffset > 0) {
            bytes.copyOfRange(0, scan.insertOffset) + newChunk + bytes.copyOfRange(scan.insertOffset, bytes.size)
        } else {
            bytes
        }
    }

    private fun buildExifChunk(tiffBytes: ByteArray): ByteArray {
        val typeBytes = TYPE_EXIF.toByteArray(StandardCharsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(tiffBytes)
        }.value.toInt()
        val buf = ByteBuffer.allocate(12 + tiffBytes.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(tiffBytes.size).put(typeBytes).put(tiffBytes).putInt(crc)
        return buf.array()
    }

    private data class ChunkLoc(val start: Int, val payloadStart: Int, val payloadEnd: Int, val end: Int)
    private data class PngScan(val exifLoc: ChunkLoc?, val insertOffset: Int)

    private fun scanChunks(bytes: ByteArray): PngScan? {
        if (!matches(bytes)) return null
        var pos = SIGNATURE.size
        var exifLoc: ChunkLoc? = null
        var insertOffset = -1
        while (pos + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            val type = String(bytes, pos + 4, 4, StandardCharsets.US_ASCII)
            val totalEnd = pos.toLong() + 12L + len.toLong()
            if (len < 0 || totalEnd > bytes.size.toLong()) return null
            val endInt = totalEnd.toInt()
            if (type == TYPE_IDAT && insertOffset < 0) insertOffset = pos
            if (type == TYPE_EXIF) exifLoc = ChunkLoc(pos, pos + 8, pos + 8 + len, endInt)
            pos = endInt
            if (type == TYPE_IEND) break
        }
        return PngScan(exifLoc, if (insertOffset > 0) insertOffset else pos)
    }
}

@Suppress("MagicNumber", "ReturnCount")
private object WebpExifCodec {
    private val RIFF = "RIFF".toByteArray(StandardCharsets.US_ASCII)
    private val WEBP = "WEBP".toByteArray(StandardCharsets.US_ASCII)
    private val EXIF_APP1_ID = "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII)
    private const val TYPE_EXIF = "EXIF"
    private const val TYPE_VP8X = "VP8X"
    private const val VP8X_EXIF_FLAG = 0x08

    fun matches(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            RIFF.indices.all { bytes[it] == RIFF[it] } &&
            WEBP.indices.all { bytes[8 + it] == WEBP[it] }

    fun hasExifChunk(bytes: ByteArray): Boolean = findExifChunk(bytes) != null

    fun extractTiff(bytes: ByteArray): ByteArray? {
        val loc = findExifChunk(bytes) ?: return null
        return stripOptionalExifPrefix(bytes.copyOfRange(loc.payloadStart, loc.payloadEnd))
    }

    fun extractTiffFromStream(input: InputStream): ByteArray? {
        val hdr = ByteArray(8)
        while (ImageExifPatcher.readExact(input, hdr, 0, 8) == 8) {
            val type = String(hdr, 0, 4, StandardCharsets.US_ASCII)
            val size = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
            val padded = size + (size and 1L)
            if (type == TYPE_EXIF) {
                val payload = ImageExifPatcher.readCappedBytes(input, size.toInt()) ?: return null
                return stripOptionalExifPrefix(payload)
            }
            if (!ImageExifPatcher.skipFully(input, padded)) return null
        }
        return null
    }

    fun patch(bytes: ByteArray, normalizedComment: String?): ByteArray? {
        val loc = findExifChunk(bytes) ?: return if (normalizedComment == null) bytes else null
        val existingTiff = stripOptionalExifPrefix(bytes.copyOfRange(loc.payloadStart, loc.payloadEnd))
        val updatedTiff = JxlTiffExifCodec.updateTiffUserComment(existingTiff, normalizedComment)
        val newChunk = if (updatedTiff.isEmpty()) ByteArray(0) else buildExifChunk(updatedTiff)
        val result = bytes.copyOfRange(0, loc.start) + newChunk + bytes.copyOfRange(loc.end, bytes.size)
        if (updatedTiff.isEmpty()) {
            clearVp8xExifFlagIfPresent(result)
        }
        ByteBuffer.wrap(result, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(result.size - 8)
        return result
    }

    private fun stripOptionalExifPrefix(payload: ByteArray): ByteArray {
        val hasPrefix = payload.size > EXIF_APP1_ID.size &&
            EXIF_APP1_ID.indices.all { payload[it] == EXIF_APP1_ID[it] }
        return if (hasPrefix) payload.copyOfRange(EXIF_APP1_ID.size, payload.size) else payload
    }

    private fun buildExifChunk(tiffBytes: ByteArray): ByteArray {
        val pad = tiffBytes.size and 1
        val buf = ByteBuffer.allocate(8 + tiffBytes.size + pad).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(TYPE_EXIF.toByteArray(StandardCharsets.US_ASCII)).putInt(tiffBytes.size).put(tiffBytes)
        if (pad == 1) buf.put(0)
        return buf.array()
    }

    private fun clearVp8xExifFlagIfPresent(webp: ByteArray) {
        if (webp.size >= 24 && String(webp, 12, 4, StandardCharsets.US_ASCII) == TYPE_VP8X) {
            webp[20] = (webp[20].toInt() and VP8X_EXIF_FLAG.inv()).toByte()
        }
    }

    private data class ChunkLoc(val start: Int, val payloadStart: Int, val payloadEnd: Int, val end: Int)

    private fun findExifChunk(bytes: ByteArray): ChunkLoc? {
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val type = String(bytes, pos, 4, StandardCharsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
            val paddedEnd = pos.toLong() + 8L + size + (size and 1L)
            if (pos + 8L + size > bytes.size.toLong()) return null
            val safeEnd = paddedEnd.coerceAtMost(bytes.size.toLong()).toInt()
            if (type == TYPE_EXIF) {
                return ChunkLoc(pos, pos + 8, pos + 8 + size.toInt(), safeEnd)
            }
            pos = safeEnd
        }
        return null
    }
}
