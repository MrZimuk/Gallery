package org.fossify.gallery.helpers

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import kotlin.math.min

/**
 * Reads and writes UTF-8 text notes in Matroska / WebM (`.mkv`, `.webm`) files
 * using standard `Segment/Tags/Tag/SimpleTag` (`COMMENT`) elements without re-encoding
 * or copying `Cluster` media streams.
 */
@Suppress("MagicNumber", "TooGenericExceptionCaught")
object MkvMetadataHelper {
    internal const val MAX_HEADER_SIZE_BYTES = 64 * 1024
    internal const val MAX_TAGS_SIZE_BYTES = 16 * 1024 * 1024
    internal const val MAX_CLUSTER_FALLBACK_HOPS = 4096
    internal const val MIN_VOID_ELEMENT_SIZE = 2L
    internal const val MAX_VINT_WIDTH = 8
    internal const val SEGMENT_VINT_HEADER_BASE = 4

    internal const val ID_EBML = 0x1A45DFA3L
    internal const val ID_DOC_TYPE = 0x4282L
    internal const val ID_SEGMENT = 0x18538067L
    internal const val ID_SEEK_HEAD = 0x114D9B74L
    internal const val ID_SEEK = 0x4DBBL
    internal const val ID_SEEK_ID = 0x53ABL
    internal const val ID_SEEK_POSITION = 0x53ACL
    internal const val ID_INFO = 0x1549A966L
    internal const val ID_TRACKS = 0x1654AE6BL
    internal const val ID_CUES = 0x1C53BB6BL
    internal const val ID_CLUSTER = 0x1F43B675L
    internal const val ID_TAGS = 0x1254C367L
    internal const val ID_VOID = 0xECL

    internal const val ID_TAG = 0x7373L
    internal const val ID_TARGETS = 0x63C0L
    internal const val ID_TARGET_TYPE_VALUE = 0x68CAL
    internal const val ID_TAG_TRACK_UID = 0x63C5L
    internal const val ID_TAG_EDITION_UID = 0x63C9L
    internal const val ID_TAG_CHAPTER_UID = 0x63C4L
    internal const val ID_TAG_ATTACHMENT_UID = 0x63C6L
    internal const val ID_SIMPLE_TAG = 0x67C8L
    internal const val ID_TAG_NAME = 0x45A3L
    internal const val ID_TAG_STRING = 0x4487L

    internal val SUPPORTED_DOCTYPES = setOf("matroska", "webm")

    fun isMatroska(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 8L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                isMatroska(FileChannelBoxChannel(raf.channel))
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isMatroska(channel: SeekableBoxChannel): Boolean = MkvContainerIO.parseContainer(channel) != null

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

    fun readComment(channel: SeekableBoxChannel): String? = MkvContainerIO.readComment(channel)

    fun writeComment(file: File, comment: String?): Boolean {
        if (!file.exists() || !file.isFile) return false
        return try {
            RandomAccessFile(file, "rw").use { raf ->
                writeComment(raf.channel, comment)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun writeComment(channel: FileChannel, comment: String?): Boolean =
        writeComment(FileChannelBoxChannel(channel), comment)

    fun writeComment(channel: SeekableBoxChannel, comment: String?): Boolean =
        MkvContainerIO.writeComment(channel, comment)
}

internal data class EbmlElement(
    val offset: Long,
    val id: Long,
    val headerSize: Long,
    val dataSize: Long
) {
    val isUnknownSize: Boolean get() = dataSize < 0L
    val payloadOffset: Long get() = offset + headerSize
    val totalSize: Long get() = if (isUnknownSize) -1L else headerSize + dataSize
    val endOffset: Long? get() = if (isUnknownSize) null else offset + headerSize + dataSize
}

private data class MkvContainer(
    val segment: EbmlElement,
    val segmentEnd: Long,
    val fileSize: Long
)

private data class MkvPreClusterScan(
    val preClusterSeekHeads: List<EbmlElement>,
    val preClusterVoids: List<EbmlElement>,
    val preClusterTags: List<EbmlElement>,
    val seekTagsOffsets: List<Long>,
    val seekCuesOffsets: List<Long>,
    val firstClusterOffset: Long?,
    val hasCluster: Boolean,
    val hasSeekHead: Boolean
)

@Suppress("MagicNumber")
private object MkvContainerIO {

    fun parseContainer(channel: SeekableBoxChannel): MkvContainer? {
        val fileSize = channel.size()
        val ebml = if (fileSize >= 8L) EbmlUtils.readElementHeader(channel, 0L, fileSize) else null
        val ebmlEnd = ebml?.takeIf {
            it.id == MkvMetadataHelper.ID_EBML &&
                !it.isUnknownSize &&
                it.dataSize in 1..MkvMetadataHelper.MAX_HEADER_SIZE_BYTES
        }?.endOffset?.takeIf { it <= fileSize } ?: return null

        val ebmlPayload = EbmlUtils.readRange(channel, ebml.payloadOffset, ebml.dataSize.toInt())
        val docType = MkvTagCodec.extractDocType(ebmlPayload)?.lowercase()
        val supportedDocType = docType == null || docType in MkvMetadataHelper.SUPPORTED_DOCTYPES
        val segment = if (supportedDocType) findSegmentElement(channel, ebmlEnd, fileSize) else null
        return segment?.let {
            val segEnd = it.endOffset?.let { end -> min(end, fileSize) } ?: fileSize
            MkvContainer(it, segEnd, fileSize)
        }
    }

    private fun findSegmentElement(channel: SeekableBoxChannel, startOffset: Long, fileSize: Long): EbmlElement? {
        var offset = startOffset
        var result: EbmlElement? = null
        var scanning = true
        while (offset < fileSize && scanning) {
            val next = EbmlUtils.readElementHeader(channel, offset, fileSize)
            val nextEnd = next?.endOffset
            when {
                next == null -> scanning = false
                next.id == MkvMetadataHelper.ID_SEGMENT -> {
                    result = next
                    scanning = false
                }
                next.id != MkvMetadataHelper.ID_VOID || nextEnd == null -> scanning = false
                else -> offset = nextEnd
            }
        }
        return result
    }

    fun readComment(channel: SeekableBoxChannel): String? {
        val container = parseContainer(channel) ?: return null
        val scan = MkvSegmentScanner.scanPreClusterAndSeek(channel, container)

        for (tagsEl in scan.preClusterTags) {
            val comment = readCommentFromTagsElement(channel, tagsEl)
            if (comment != null) return comment
        }

        for (seekTagsOffset in scan.seekTagsOffsets) {
            val tagsEl = EbmlUtils.readElementHeader(channel, seekTagsOffset, container.segmentEnd)
            if (tagsEl != null && tagsEl.id == MkvMetadataHelper.ID_TAGS && !tagsEl.isUnknownSize) {
                val comment = readCommentFromTagsElement(channel, tagsEl)
                if (comment != null) return comment
            }
        }

        val postTags = if (scan.hasCluster) findPostClusterTags(channel, container, scan) else emptyList()
        return postTags.firstNotNullOfOrNull { readCommentFromTagsElement(channel, it) }
    }

    fun writeComment(channel: SeekableBoxChannel, comment: String?): Boolean {
        val container = parseContainer(channel) ?: return false
        val scan = MkvSegmentScanner.scanPreClusterAndSeek(channel, container)
        val postTags = if (scan.hasCluster) findPostClusterTags(channel, container, scan) else emptyList()

        val allTags = scan.preClusterTags + postTags
        val targetTags = selectTargetTagsElement(channel, allTags)
        val existingTagsPayload = targetTags?.takeIf {
            !it.isUnknownSize && it.dataSize in 0..MkvMetadataHelper.MAX_TAGS_SIZE_BYTES
        }?.let { EbmlUtils.readRange(channel, it.payloadOffset, it.dataSize.toInt()) }

        val normalizedComment = comment?.takeIf { it.isNotBlank() }
        val updatedTagsPayload = MkvTagCodec.buildUpdatedTagsPayload(existingTagsPayload, normalizedComment)
        return MkvTagWriter.applyUpdate(channel, container, scan, targetTags, updatedTagsPayload)
    }

    private fun findPostClusterTags(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        scan: MkvPreClusterScan
    ): List<EbmlElement> {
        val found = ArrayList<EbmlElement>()
        val seenOffsets = HashSet<Long>()
        val clusterStart = scan.firstClusterOffset ?: Long.MAX_VALUE

        for (offset in scan.seekTagsOffsets) {
            if (offset >= clusterStart && seenOffsets.add(offset)) {
                val el = EbmlUtils.readElementHeader(channel, offset, container.segmentEnd)
                if (el != null && el.id == MkvMetadataHelper.ID_TAGS && !el.isUnknownSize) {
                    found.add(el)
                }
            }
        }

        val cuesTailStart = resolveTailStartFromCues(channel, container, scan.seekCuesOffsets)
        when {
            cuesTailStart != null -> {
                collectTagsSequential(
                    channel = channel,
                    startOffset = cuesTailStart,
                    segmentEnd = container.segmentEnd,
                    maxHops = Int.MAX_VALUE,
                    seenOffsets = seenOffsets,
                    out = found
                )
            }
            found.isEmpty() && scan.firstClusterOffset != null -> {
                collectTagsSequential(
                    channel = channel,
                    startOffset = scan.firstClusterOffset,
                    segmentEnd = container.segmentEnd,
                    maxHops = MkvMetadataHelper.MAX_CLUSTER_FALLBACK_HOPS,
                    seenOffsets = seenOffsets,
                    out = found
                )
            }
        }
        return found
    }

    private fun resolveTailStartFromCues(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        seekCuesOffsets: List<Long>
    ): Long? {
        for (cuesOffset in seekCuesOffsets) {
            val cuesEl = EbmlUtils.readElementHeader(channel, cuesOffset, container.segmentEnd)
            if (cuesEl != null && cuesEl.id == MkvMetadataHelper.ID_CUES && !cuesEl.isUnknownSize) {
                return cuesEl.endOffset ?: cuesOffset
            }
        }
        return null
    }

    private fun collectTagsSequential(
        channel: SeekableBoxChannel,
        startOffset: Long,
        segmentEnd: Long,
        maxHops: Int,
        seenOffsets: MutableSet<Long>,
        out: MutableList<EbmlElement>
    ) {
        var offset = startOffset
        var hops = 0
        var scanning = true
        while (offset < segmentEnd && hops < maxHops && scanning) {
            val el = EbmlUtils.readElementHeader(channel, offset, segmentEnd)
            if (el == null) {
                scanning = false
            } else {
                if (el.id == MkvMetadataHelper.ID_TAGS && !el.isUnknownSize && seenOffsets.add(el.offset)) {
                    out.add(el)
                }
                val next = el.endOffset
                if (next == null || next <= offset) {
                    scanning = false
                } else {
                    offset = next
                    hops++
                }
            }
        }
    }

    private fun readCommentFromTagsElement(channel: SeekableBoxChannel, tagsEl: EbmlElement): String? {
        if (tagsEl.isUnknownSize || tagsEl.dataSize !in 1..MkvMetadataHelper.MAX_TAGS_SIZE_BYTES) return null
        val payload = EbmlUtils.readRange(channel, tagsEl.payloadOffset, tagsEl.dataSize.toInt())
        return MkvTagCodec.extractCommentFromTags(payload)
    }

    private fun selectTargetTagsElement(
        channel: SeekableBoxChannel,
        tagsElements: List<EbmlElement>
    ): EbmlElement? {
        if (tagsElements.isEmpty()) return null
        return tagsElements.firstOrNull { readCommentFromTagsElement(channel, it) != null } ?: tagsElements.first()
    }
}

private object MkvTagWriter {

    fun applyUpdate(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        scan: MkvPreClusterScan,
        targetTags: EbmlElement?,
        updatedTagsPayload: ByteArray?
    ): Boolean {
        val fileSize = container.fileSize
        if (updatedTagsPayload == null) {
            return clearTags(channel, container, scan, targetTags, fileSize)
        }

        val newTagsBytes = EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAGS, updatedTagsPayload)
        if (targetTags != null && tryUpdateTagsInPlace(channel, container, targetTags, newTagsBytes, fileSize)) {
            return true
        }

        val voidSlot = scan.preClusterVoids.firstOrNull { !it.isUnknownSize && it.totalSize >= newTagsBytes.size }
        if (voidSlot != null) {
            writeTagsIntoVoidSlot(channel, voidSlot, newTagsBytes, updatedTagsPayload)
            if (targetTags != null && targetTags.offset != voidSlot.offset) {
                EbmlVint.voidOutElement(channel, targetTags)
            }
            MkvSeekHeadUpdater.updateTagsSeekEntry(channel, container, scan.preClusterSeekHeads, voidSlot.offset)
            channel.force()
            return true
        }

        return appendTagsAtEofAndCleanup(channel, container, scan, targetTags, newTagsBytes, fileSize)
    }

    private fun clearTags(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        scan: MkvPreClusterScan,
        targetTags: EbmlElement?,
        fileSize: Long
    ): Boolean {
        if (targetTags == null) return true
        val tagsEnd = targetTags.endOffset ?: return false
        val adjacentVoid = EbmlVint.countAdjacentVoidBytes(channel, tagsEnd, container.segmentEnd)
        val totalSpanEnd = tagsEnd + adjacentVoid
        if (totalSpanEnd == fileSize && container.segment.payloadOffset <= targetTags.offset) {
            val newSegmentPayload = targetTags.offset - container.segment.payloadOffset
            updateSegmentSizeIfNeeded(channel, container.segment, newSegmentPayload)
            channel.truncate(targetTags.offset)
        } else {
            EbmlVint.voidOutElement(channel, targetTags)
        }
        MkvSeekHeadUpdater.clearTagsSeekEntry(channel, scan.preClusterSeekHeads)
        channel.force()
        return true
    }

    private fun tryUpdateTagsInPlace(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        targetTags: EbmlElement,
        newTagsBytes: ByteArray,
        fileSize: Long
    ): Boolean {
        val oldEnd = targetTags.endOffset ?: return false
        val adjacentVoid = EbmlVint.countAdjacentVoidBytes(channel, oldEnd, container.segmentEnd)
        val available = targetTags.totalSize + adjacentVoid
        val isAtEof = oldEnd + adjacentVoid == fileSize && container.segmentEnd == fileSize

        if (isAtEof) {
            val newEnd = targetTags.offset + newTagsBytes.size
            val newSegmentPayload = newEnd - container.segment.payloadOffset
            if (!canResizeSegment(container.segment, newSegmentPayload)) return false
            channel.writeAt(targetTags.offset, newTagsBytes)
            if (newEnd < fileSize) {
                channel.truncate(newEnd)
            }
            updateSegmentSizeIfNeeded(channel, container.segment, newSegmentPayload)
            channel.force()
            return true
        }

        if (available < newTagsBytes.size.toLong()) return false
        writeWithVoidRemainder(channel, targetTags.offset, available, newTagsBytes)
        channel.force()
        return true
    }

    private fun writeTagsIntoVoidSlot(
        channel: SeekableBoxChannel,
        voidSlot: EbmlElement,
        newTagsBytes: ByteArray,
        tagsPayload: ByteArray
    ) {
        val diff = voidSlot.totalSize - newTagsBytes.size.toLong()
        val finalTagsBytes = if (diff == 1L) {
            val oldSizeWidth = EbmlVint.minimalVintWidth(tagsPayload.size.toLong())
            EbmlVint.serializeElementWithSizeWidth(MkvMetadataHelper.ID_TAGS, tagsPayload, oldSizeWidth + 1)
                ?: error("Cannot pad Tags VINT width")
        } else {
            newTagsBytes
        }
        writeWithVoidRemainder(channel, voidSlot.offset, voidSlot.totalSize, finalTagsBytes)
    }

    private fun writeWithVoidRemainder(
        channel: SeekableBoxChannel,
        offset: Long,
        totalSpace: Long,
        elementBytes: ByteArray
    ) {
        var bytesToWrite = elementBytes
        var diff = totalSpace - bytesToWrite.size.toLong()
        if (diff == 1L) {
            bytesToWrite = EbmlVint.widenElementSizeVint(bytesToWrite) ?: error("Cannot absorb 1-byte gap")
            diff = totalSpace - bytesToWrite.size.toLong()
        }
        channel.writeAt(offset, bytesToWrite)
        if (diff >= MkvMetadataHelper.MIN_VOID_ELEMENT_SIZE) {
            channel.writeAt(offset + bytesToWrite.size, EbmlVint.buildVoidElement(diff))
        }
    }

    private fun appendTagsAtEofAndCleanup(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        scan: MkvPreClusterScan,
        targetTags: EbmlElement?,
        newTagsBytes: ByteArray,
        fileSize: Long
    ): Boolean {
        val appendOffset = fileSize
        val newEnd = appendOffset + newTagsBytes.size
        val newSegmentPayload = newEnd - container.segment.payloadOffset
        if (!canResizeSegment(container.segment, newSegmentPayload)) return false

        channel.writeAt(appendOffset, newTagsBytes)
        channel.force()

        updateSegmentSizeIfNeeded(channel, container.segment, newSegmentPayload)
        channel.force()

        if (targetTags != null) {
            EbmlVint.voidOutElement(channel, targetTags)
            channel.force()
        }

        MkvSeekHeadUpdater.updateTagsSeekEntry(channel, container, scan.preClusterSeekHeads, appendOffset)
        channel.force()
        return true
    }

    private fun canResizeSegment(segment: EbmlElement, newPayloadSize: Long): Boolean {
        if (segment.isUnknownSize) return true
        val width = segment.headerSize.toInt() - MkvMetadataHelper.SEGMENT_VINT_HEADER_BASE
        return width in 1..MkvMetadataHelper.MAX_VINT_WIDTH && EbmlVint.fitsVintWidth(newPayloadSize, width)
    }

    private fun updateSegmentSizeIfNeeded(channel: SeekableBoxChannel, segment: EbmlElement, newPayloadSize: Long) {
        if (segment.isUnknownSize) return
        val width = segment.headerSize.toInt() - MkvMetadataHelper.SEGMENT_VINT_HEADER_BASE
        val sizeBytes = EbmlVint.encodeVintWithWidth(newPayloadSize, width)
        channel.writeAt(segment.offset + MkvMetadataHelper.SEGMENT_VINT_HEADER_BASE, sizeBytes)
    }
}

@Suppress("MagicNumber")
private object MkvSegmentScanner {
    private const val MAX_SCAN_SEEK_HEAD = 256 * 1024

    private class ScanLists {
        val seekHeads = ArrayList<EbmlElement>()
        val voids = ArrayList<EbmlElement>()
        val tags = ArrayList<EbmlElement>()
        val seekTagsOffsets = ArrayList<Long>()
        val seekCuesOffsets = ArrayList<Long>()
        var firstClusterOffset: Long? = null
    }

    fun scanPreClusterAndSeek(channel: SeekableBoxChannel, container: MkvContainer): MkvPreClusterScan {
        val state = ScanLists()
        var offset = container.segment.payloadOffset
        var scanning = true
        while (offset < container.segmentEnd && scanning) {
            val el = EbmlUtils.readElementHeader(channel, offset, container.segmentEnd)
            if (el == null) {
                scanning = false
            } else if (el.id == MkvMetadataHelper.ID_CLUSTER) {
                state.firstClusterOffset = el.offset
                scanning = false
            } else {
                recordPreClusterElement(channel, container.segment.payloadOffset, el, state)
                val next = el.endOffset
                if (next == null || next <= offset) {
                    scanning = false
                } else {
                    offset = next
                }
            }
        }

        return MkvPreClusterScan(
            preClusterSeekHeads = state.seekHeads,
            preClusterVoids = state.voids,
            preClusterTags = state.tags,
            seekTagsOffsets = state.seekTagsOffsets,
            seekCuesOffsets = state.seekCuesOffsets,
            firstClusterOffset = state.firstClusterOffset,
            hasCluster = state.firstClusterOffset != null,
            hasSeekHead = state.seekHeads.isNotEmpty()
        )
    }

    private fun recordPreClusterElement(
        channel: SeekableBoxChannel,
        segmentPayloadOffset: Long,
        el: EbmlElement,
        state: ScanLists
    ) {
        when (el.id) {
            MkvMetadataHelper.ID_SEEK_HEAD -> {
                state.seekHeads.add(el)
                collectSeekEntries(channel, segmentPayloadOffset, el, state.seekTagsOffsets, state.seekCuesOffsets)
            }
            MkvMetadataHelper.ID_VOID -> if (!el.isUnknownSize) state.voids.add(el)
            MkvMetadataHelper.ID_TAGS -> if (!el.isUnknownSize) state.tags.add(el)
        }
    }

    private fun collectSeekEntries(
        channel: SeekableBoxChannel,
        segmentPayloadOffset: Long,
        seekHead: EbmlElement,
        seekTagsOffsets: MutableList<Long>,
        seekCuesOffsets: MutableList<Long>
    ) {
        if (seekHead.isUnknownSize || seekHead.dataSize !in 1..MAX_SCAN_SEEK_HEAD) return
        val payload = EbmlUtils.readRange(channel, seekHead.payloadOffset, seekHead.dataSize.toInt())
        val children = EbmlUtils.parseElements(payload, 0, payload.size) ?: return
        children
            .filter { it.id == MkvMetadataHelper.ID_SEEK && !it.isUnknownSize }
            .forEach { child ->
                val pair = parseSeekEntry(payload, child)
                when (pair?.first) {
                    MkvMetadataHelper.ID_TAGS -> seekTagsOffsets.add(segmentPayloadOffset + pair.second)
                    MkvMetadataHelper.ID_CUES -> seekCuesOffsets.add(segmentPayloadOffset + pair.second)
                }
            }
    }

    private fun parseSeekEntry(payload: ByteArray, seekEl: EbmlElement): Pair<Long, Long>? {
        val seekChildren = EbmlUtils.parseElements(
            payload,
            seekEl.payloadOffset.toInt(),
            seekEl.endOffset!!.toInt()
        ) ?: return null
        var targetId: Long? = null
        var position: Long? = null
        for (entry in seekChildren) {
            when (entry.id) {
                MkvMetadataHelper.ID_SEEK_ID -> {
                    if (!entry.isUnknownSize && entry.dataSize in 1..4) {
                        targetId = EbmlUtils.readUint(payload, entry)
                    }
                }
                MkvMetadataHelper.ID_SEEK_POSITION -> position = EbmlUtils.readUint(payload, entry)
            }
        }
        return if (targetId != null && position != null) targetId to position else null
    }
}

@Suppress("MagicNumber")
private object MkvSeekHeadUpdater {
    private const val MAX_SEEK_HEAD = 256 * 1024

    fun updateTagsSeekEntry(
        channel: SeekableBoxChannel,
        container: MkvContainer,
        seekHeads: List<EbmlElement>,
        newTagsOffset: Long
    ) {
        val relativePos = newTagsOffset - container.segment.payloadOffset
        if (relativePos < 0L) return
        val newPosBytes = EbmlUtils.encodeUint(relativePos)
        seekHeads
            .filter { !it.isUnknownSize && it.dataSize in 1..MAX_SEEK_HEAD }
            .forEach { seekHead ->
                val payload = EbmlUtils.readRange(channel, seekHead.payloadOffset, seekHead.dataSize.toInt())
                for (posEntry in findTagsSeekOffsetsInPayload(payload)) {
                    val posDataLen = posEntry.dataSize.toInt()
                    if (newPosBytes.size <= posDataLen) {
                        val padded = ByteArray(posDataLen)
                        System.arraycopy(newPosBytes, 0, padded, posDataLen - newPosBytes.size, newPosBytes.size)
                        channel.writeAt(seekHead.payloadOffset + posEntry.payloadOffset, padded)
                    } else {
                        voidSeekEntryInPayload(channel, seekHead, payload, posEntry.offset)
                    }
                }
            }
    }

    fun clearTagsSeekEntry(channel: SeekableBoxChannel, seekHeads: List<EbmlElement>) {
        seekHeads
            .filter { !it.isUnknownSize && it.dataSize in 1..MAX_SEEK_HEAD }
            .forEach { seekHead ->
                val payload = EbmlUtils.readRange(channel, seekHead.payloadOffset, seekHead.dataSize.toInt())
                for (posEntry in findTagsSeekOffsetsInPayload(payload)) {
                    voidSeekEntryInPayload(channel, seekHead, payload, posEntry.offset)
                }
            }
    }

    private fun findTagsSeekOffsetsInPayload(payload: ByteArray): List<EbmlElement> {
        val children = EbmlUtils.parseElements(payload, 0, payload.size) ?: return emptyList()
        return children
            .filter { it.id == MkvMetadataHelper.ID_SEEK && !it.isUnknownSize }
            .mapNotNull { extractTagsPosIfMatch(payload, it) }
    }

    private fun extractTagsPosIfMatch(payload: ByteArray, seekEl: EbmlElement): EbmlElement? {
        val seekChildren = EbmlUtils.parseElements(
            payload,
            seekEl.payloadOffset.toInt(),
            seekEl.endOffset!!.toInt()
        ) ?: return null
        val idEl = seekChildren.firstOrNull { it.id == MkvMetadataHelper.ID_SEEK_ID } ?: return null
        val posEl = seekChildren.firstOrNull {
            it.id == MkvMetadataHelper.ID_SEEK_POSITION && !it.isUnknownSize
        } ?: return null
        return if (EbmlUtils.readUint(payload, idEl) == MkvMetadataHelper.ID_TAGS) posEl else null
    }

    private fun voidSeekEntryInPayload(
        channel: SeekableBoxChannel,
        seekHead: EbmlElement,
        payload: ByteArray,
        posEntryOffsetInPayload: Long
    ) {
        val children = EbmlUtils.parseElements(payload, 0, payload.size) ?: return
        val parentSeek = children.firstOrNull {
            !it.isUnknownSize && posEntryOffsetInPayload >= it.offset && posEntryOffsetInPayload < it.endOffset!!
        } ?: return
        if (parentSeek.totalSize < MkvMetadataHelper.MIN_VOID_ELEMENT_SIZE) return
        val voidHeader = EbmlVint.buildVoidHeaderForTotalSize(parentSeek.totalSize)
        channel.writeAt(seekHead.payloadOffset + parentSeek.offset, voidHeader)
        val rest = (parentSeek.headerSize.toInt() - voidHeader.size).coerceAtLeast(0)
        if (rest > 0) {
            channel.writeAt(seekHead.payloadOffset + parentSeek.offset + voidHeader.size, ByteArray(rest))
        }
    }
}

@Suppress("MagicNumber")
private object MkvTagCodec {
    private const val SEGMENT_TARGET_TYPE_VALUE = 50L
    private const val COMMENT_KEY = "COMMENT"
    private const val DESCRIPTION_KEY = "DESCRIPTION"

    private data class ParsedSimpleTag(val name: String, val value: String?, val rawElementBytes: ByteArray)
    private data class ParsedTag(
        val isSegmentGlobal: Boolean,
        val targetsBytes: ByteArray?,
        val otherChildBytes: List<ByteArray>,
        val simpleTags: List<ParsedSimpleTag>,
        val rawTagBytes: ByteArray
    )

    fun extractDocType(ebmlPayload: ByteArray): String? {
        val elements = EbmlUtils.parseElements(ebmlPayload, 0, ebmlPayload.size) ?: return null
        val docTypeEl = elements.firstOrNull { it.id == MkvMetadataHelper.ID_DOC_TYPE && !it.isUnknownSize }
            ?: return null
        return EbmlUtils.readUtf8(ebmlPayload, docTypeEl).trimEnd('\u0000')
    }

    fun extractCommentFromTags(tagsPayload: ByteArray): String? {
        val tagElements = EbmlUtils.parseElements(tagsPayload, 0, tagsPayload.size) ?: return null
        var descriptionFallback: String? = null
        tagElements
            .filter { it.id == MkvMetadataHelper.ID_TAG && !it.isUnknownSize }
            .forEach { tagEl ->
                val (comment, description) = extractFromSingleTag(tagsPayload, tagEl)
                if (comment != null) return comment
                if (descriptionFallback == null && description != null) {
                    descriptionFallback = description
                }
            }
        return descriptionFallback
    }

    private fun extractFromSingleTag(tagsPayload: ByteArray, tagEl: EbmlElement): Pair<String?, String?> {
        val parsed = parseTagElement(tagsPayload, tagEl) ?: return null to null
        if (!parsed.isSegmentGlobal) return null to null
        var description: String? = null
        for (st in parsed.simpleTags) {
            val text = st.value?.takeIf { it.isNotBlank() }
            if (text != null) {
                if (st.name.equals(COMMENT_KEY, ignoreCase = true)) {
                    return text to description
                }
                if (description == null && st.name.equals(DESCRIPTION_KEY, ignoreCase = true)) {
                    description = text
                }
            }
        }
        return null to description
    }

    fun buildUpdatedTagsPayload(existingTagsPayload: ByteArray?, comment: String?): ByteArray? {
        val existingTags = parseExistingTags(existingTagsPayload)
        val out = ByteArrayOutputStream()
        var handledGlobal = false
        for (tag in existingTags) {
            if (!tag.isSegmentGlobal) {
                out.write(tag.rawTagBytes)
            } else {
                val commentForTag = if (!handledGlobal) comment else null
                handledGlobal = true
                rebuildGlobalTag(tag, commentForTag, stripDescription = comment == null)?.let { out.write(it) }
            }
        }

        if (!handledGlobal && comment != null) {
            out.write(buildFreshGlobalTag(comment))
        }
        val bytes = out.toByteArray()
        return if (bytes.isEmpty()) null else bytes
    }

    private fun parseExistingTags(existingTagsPayload: ByteArray?): List<ParsedTag> {
        if (existingTagsPayload == null) return emptyList()
        val elements = EbmlUtils.parseElements(existingTagsPayload, 0, existingTagsPayload.size) ?: return emptyList()
        return elements
            .filter { it.id == MkvMetadataHelper.ID_TAG && !it.isUnknownSize }
            .mapNotNull { parseTagElement(existingTagsPayload, it) }
    }

    private fun parseTagElement(data: ByteArray, tagEl: EbmlElement): ParsedTag? {
        val start = tagEl.payloadOffset.toInt()
        val end = tagEl.endOffset!!.toInt()
        val children = EbmlUtils.parseElements(data, start, end) ?: return null

        var targetsBytes: ByteArray? = null
        var isGlobal = true
        val simpleTags = ArrayList<ParsedSimpleTag>()
        val others = ArrayList<ByteArray>()

        children.filter { !it.isUnknownSize }.forEach { child ->
            val childBytes = data.copyOfRange(child.offset.toInt(), child.endOffset!!.toInt())
            when (child.id) {
                MkvMetadataHelper.ID_TARGETS -> {
                    targetsBytes = data.copyOfRange(child.payloadOffset.toInt(), child.endOffset!!.toInt())
                    isGlobal = isGlobalTargets(data, child)
                }
                MkvMetadataHelper.ID_SIMPLE_TAG -> {
                    parseSimpleTag(data, child, childBytes)?.let { simpleTags.add(it) }
                }
                else -> others.add(childBytes)
            }
        }

        val rawBytes = data.copyOfRange(tagEl.offset.toInt(), end)
        return ParsedTag(isGlobal, targetsBytes, others, simpleTags, rawBytes)
    }

    private fun isGlobalTargets(data: ByteArray, targetsEl: EbmlElement): Boolean {
        val children = EbmlUtils.parseElements(
            data,
            targetsEl.payloadOffset.toInt(),
            targetsEl.endOffset!!.toInt()
        ) ?: return true

        for (child in children) {
            when (child.id) {
                MkvMetadataHelper.ID_TAG_TRACK_UID,
                MkvMetadataHelper.ID_TAG_EDITION_UID,
                MkvMetadataHelper.ID_TAG_CHAPTER_UID,
                MkvMetadataHelper.ID_TAG_ATTACHMENT_UID -> return false
                MkvMetadataHelper.ID_TARGET_TYPE_VALUE -> {
                    val value = EbmlUtils.readUint(data, child)
                    if (value != null && value != SEGMENT_TARGET_TYPE_VALUE) return false
                }
            }
        }
        return true
    }

    private fun parseSimpleTag(data: ByteArray, simpleEl: EbmlElement, rawBytes: ByteArray): ParsedSimpleTag? {
        val children = EbmlUtils.parseElements(
            data,
            simpleEl.payloadOffset.toInt(),
            simpleEl.endOffset!!.toInt()
        ) ?: return null
        var name: String? = null
        var value: String? = null
        children.filter { !it.isUnknownSize }.forEach { child ->
            when (child.id) {
                MkvMetadataHelper.ID_TAG_NAME -> name = EbmlUtils.readUtf8(data, child).trimEnd('\u0000')
                MkvMetadataHelper.ID_TAG_STRING -> value = EbmlUtils.readUtf8(data, child)
            }
        }
        val tagName = name ?: return null
        return ParsedSimpleTag(tagName, value, rawBytes)
    }

    private fun rebuildGlobalTag(tag: ParsedTag, comment: String?, stripDescription: Boolean): ByteArray? {
        val keptSimpleTags = tag.simpleTags.filter { st ->
            !st.name.equals(COMMENT_KEY, ignoreCase = true) &&
                !(stripDescription && st.name.equals(DESCRIPTION_KEY, ignoreCase = true))
        }
        if (keptSimpleTags.isEmpty() && comment == null && tag.otherChildBytes.isEmpty()) {
            return null
        }

        val payload = ByteArrayOutputStream()
        payload.write(EbmlUtils.serializeElement(MkvMetadataHelper.ID_TARGETS, tag.targetsBytes ?: ByteArray(0)))
        tag.otherChildBytes.forEach { payload.write(it) }
        keptSimpleTags.forEach { payload.write(it.rawElementBytes) }
        if (comment != null) {
            payload.write(buildCommentSimpleTag(COMMENT_KEY, comment))
        }
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG, payload.toByteArray())
    }

    private fun buildFreshGlobalTag(comment: String): ByteArray {
        val targetsPayload = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TARGET_TYPE_VALUE,
            EbmlUtils.encodeUint(SEGMENT_TARGET_TYPE_VALUE)
        )
        val payload = ByteArrayOutputStream()
        payload.write(EbmlUtils.serializeElement(MkvMetadataHelper.ID_TARGETS, targetsPayload))
        payload.write(buildCommentSimpleTag(COMMENT_KEY, comment))
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG, payload.toByteArray())
    }
}

private fun buildCommentSimpleTag(key: String, comment: String): ByteArray {
    val payload = ByteArrayOutputStream()
    val nameBytes = key.toByteArray(StandardCharsets.UTF_8)
    val valueBytes = comment.toByteArray(StandardCharsets.UTF_8)
    payload.write(EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG_NAME, nameBytes))
    payload.write(EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG_STRING, valueBytes))
    return EbmlUtils.serializeElement(MkvMetadataHelper.ID_SIMPLE_TAG, payload.toByteArray())
}

@Suppress("MagicNumber", "ReturnCount")
internal object EbmlUtils {
    private const val UNKNOWN_DATA_SIZE = -1L
    private const val MAX_ELEMENT_ID_WIDTH = 4
    private const val MAX_VINT_WIDTH = 8

    fun readElementHeader(channel: SeekableBoxChannel, offset: Long, limit: Long): EbmlElement? {
        if (offset < 0L || offset >= limit) return null
        val probeLen = min(12L, limit - offset).toInt()
        val buf = ByteArray(probeLen)
        val read = channel.readAt(offset, buf)
        if (read < 2) return null
        return parseElementHeaderFromBytes(buf, 0, read, offset)
    }

    fun parseElements(data: ByteArray, start: Int, end: Int): List<EbmlElement>? {
        val elements = ArrayList<EbmlElement>()
        var pos = start
        while (pos < end) {
            val el = parseElementHeaderFromBytes(data, pos, end, pos.toLong()) ?: return null
            if (el.isUnknownSize) return null
            val next = el.endOffset?.toInt() ?: return null
            if (next > end || next <= pos) return null
            elements.add(el)
            pos = next
        }
        return elements
    }

    internal fun parseElementHeaderFromBytes(
        data: ByteArray,
        pos: Int,
        end: Int,
        baseOffset: Long
    ): EbmlElement? {
        if (pos >= end) return null
        val idPair = readVint(data, pos, end, maxWidth = MAX_ELEMENT_ID_WIDTH, maskLeadingBit = false) ?: return null
        val sizePair = readVint(
            data,
            pos + idPair.second,
            end,
            maxWidth = MAX_VINT_WIDTH,
            maskLeadingBit = true
        ) ?: return null
        val headerSize = (idPair.second + sizePair.second).toLong()
        return EbmlElement(baseOffset, idPair.first, headerSize, sizePair.first)
    }

    private fun readVint(
        data: ByteArray,
        pos: Int,
        end: Int,
        maxWidth: Int,
        maskLeadingBit: Boolean
    ): Pair<Long, Int>? {
        if (pos >= end) return null
        val first = data[pos].toInt() and 0xFF
        if (first == 0) return null
        val leadingZeros = Integer.numberOfLeadingZeros(first) - 24
        val width = leadingZeros + 1
        if (width !in 1..maxWidth || pos + width > end) return null

        var value = (if (maskLeadingBit) first and ((1 shl (8 - width)) - 1) else first).toLong()
        for (i in 1 until width) {
            value = (value shl 8) or (data[pos + i].toInt() and 0xFF).toLong()
        }
        if (maskLeadingBit) {
            val unknownSentinel = (1L shl (7 * width)) - 1L
            if (value == unknownSentinel) {
                return UNKNOWN_DATA_SIZE to width
            }
        }
        return value to width
    }

    fun readRange(channel: SeekableBoxChannel, offset: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        channel.readAt(offset, buf)
        return buf
    }

    fun readUint(data: ByteArray, el: EbmlElement): Long? {
        if (el.isUnknownSize || el.dataSize !in 1..8) return null
        val start = el.payloadOffset.toInt()
        val end = start + el.dataSize.toInt()
        if (end > data.size) return null
        var value = 0L
        for (i in start until end) {
            value = (value shl 8) or (data[i].toInt() and 0xFF).toLong()
        }
        return value
    }

    fun readUtf8(data: ByteArray, el: EbmlElement): String {
        val start = el.payloadOffset.toInt()
        val end = start + el.dataSize.toInt()
        return String(data, start, end - start, StandardCharsets.UTF_8)
    }

    fun encodeUint(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val out = ArrayList<Byte>(8)
        var v = value
        while (v != 0L) {
            out.add((v and 0xFFL).toByte())
            v = v ushr 8
        }
        out.reverse()
        return out.toByteArray()
    }

    fun encodeId(id: Long): ByteArray {
        val width = when {
            id ushr 24 != 0L -> 4
            id ushr 16 != 0L -> 3
            id ushr 8 != 0L -> 2
            else -> 1
        }
        return ByteArray(width) { idx ->
            ((id ushr ((width - 1 - idx) * 8)) and 0xFFL).toByte()
        }
    }

    fun serializeElement(id: Long, payload: ByteArray): ByteArray =
        EbmlVint.serializeElementWithSizeWidth(id, payload, EbmlVint.minimalVintWidth(payload.size.toLong()))!!
}

@Suppress("MagicNumber")
internal object EbmlVint {

    fun minimalVintWidth(value: Long): Int {
        for (width in 1..MkvMetadataHelper.MAX_VINT_WIDTH) {
            if (fitsVintWidth(value, width)) return width
        }
        error("Value too large for EBML VINT: $value")
    }

    fun fitsVintWidth(value: Long, width: Int): Boolean {
        if (value < 0L || width !in 1..MkvMetadataHelper.MAX_VINT_WIDTH) return false
        val maxVal = (1L shl (7 * width)) - 2L
        return value <= maxVal
    }

    fun encodeVintWithWidth(value: Long, width: Int): ByteArray {
        require(fitsVintWidth(value, width)) { "Value $value does not fit in VINT width $width" }
        val bytes = ByteArray(width)
        var v = value
        for (i in width - 1 downTo 0) {
            bytes[i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
        bytes[0] = (bytes[0].toInt() or (1 shl (8 - width))).toByte()
        return bytes
    }

    fun serializeElementWithSizeWidth(id: Long, payload: ByteArray, sizeWidth: Int): ByteArray? {
        if (sizeWidth > MkvMetadataHelper.MAX_VINT_WIDTH || !fitsVintWidth(payload.size.toLong(), sizeWidth)) {
            return null
        }
        val idBytes = EbmlUtils.encodeId(id)
        val sizeBytes = encodeVintWithWidth(payload.size.toLong(), sizeWidth)
        val out = ByteArrayOutputStream(idBytes.size + sizeBytes.size + payload.size)
        out.write(idBytes)
        out.write(sizeBytes)
        out.write(payload)
        return out.toByteArray()
    }

    fun widenElementSizeVint(elementBytes: ByteArray): ByteArray? {
        val header = EbmlUtils.parseElementHeaderFromBytes(elementBytes, 0, elementBytes.size, 0L) ?: return null
        if (header.isUnknownSize) return null
        val idLen = EbmlUtils.encodeId(header.id).size
        val oldSizeWidth = header.headerSize.toInt() - idLen
        val payload = elementBytes.copyOfRange(header.headerSize.toInt(), elementBytes.size)
        return serializeElementWithSizeWidth(header.id, payload, oldSizeWidth + 1)
    }

    fun buildVoidElement(totalSize: Long): ByteArray {
        val header = buildVoidHeaderForTotalSize(totalSize)
        val payloadLen = (totalSize - header.size).toInt().coerceAtLeast(0)
        return header + ByteArray(payloadLen)
    }

    fun buildVoidHeaderForTotalSize(totalSize: Long): ByteArray {
        require(totalSize >= MkvMetadataHelper.MIN_VOID_ELEMENT_SIZE) { "Void element requires at least 2 bytes" }
        for (width in 1..MkvMetadataHelper.MAX_VINT_WIDTH) {
            val payloadSize = totalSize - (1 + width)
            if (payloadSize >= 0L && fitsVintWidth(payloadSize, width)) {
                return EbmlUtils.encodeId(MkvMetadataHelper.ID_VOID) + encodeVintWithWidth(payloadSize, width)
            }
        }
        error("Total Void size out of EBML range: $totalSize")
    }

    fun countAdjacentVoidBytes(channel: SeekableBoxChannel, startOffset: Long, limit: Long): Long {
        var total = 0L
        var offset = startOffset
        var scanning = true
        while (offset < limit && scanning) {
            val el = EbmlUtils.readElementHeader(channel, offset, limit)
            val voidEnd = el?.takeIf { it.id == MkvMetadataHelper.ID_VOID }?.endOffset
            if (voidEnd == null) {
                scanning = false
            } else {
                total += el.totalSize
                offset = voidEnd
            }
        }
        return total
    }

    fun voidOutElement(channel: SeekableBoxChannel, element: EbmlElement) {
        if (element.isUnknownSize || element.totalSize < MkvMetadataHelper.MIN_VOID_ELEMENT_SIZE) return
        val voidHeader = buildVoidHeaderForTotalSize(element.totalSize)
        channel.writeAt(element.offset, voidHeader)
        val wipeLength = if (element.totalSize <= MkvMetadataHelper.MAX_TAGS_SIZE_BYTES) {
            element.totalSize - voidHeader.size
        } else {
            (element.headerSize - voidHeader.size).coerceAtLeast(0L)
        }
        if (wipeLength > 0L) {
            val zeros = ByteArray(minOf(wipeLength, 8192L).toInt())
            var written = 0L
            while (written < wipeLength) {
                val chunk = minOf(zeros.size.toLong(), wipeLength - written).toInt()
                val buf = if (chunk == zeros.size) zeros else ByteArray(chunk)
                channel.writeAt(element.offset + voidHeader.size + written, buf)
                written += chunk
            }
        }
    }
}
