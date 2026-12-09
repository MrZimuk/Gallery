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

class MkvMetadataHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun appendReadUpdateClearPreservesClustersAndCues() {
        val file = tempFolder.newFile("sample.mkv")
        val clusterPayload = ByteArray(1024) { (it % 251).toByte() }
        val cuesPayload = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        file.writeBytes(
            buildMkvFile(
                docType = "matroska",
                includeSeekHead = true,
                preClusterElements = emptyList(),
                clusterPayload = clusterPayload,
                cuesPayload = cuesPayload,
            )
        )

        assertTrue(MkvMetadataHelper.isMatroska(file))
        assertNull(MkvMetadataHelper.readComment(file))

        val initialBytes = file.readBytes()
        val clusterIndex = indexOfBytes(initialBytes, clusterPayload)
        val cuesIndex = indexOfBytes(initialBytes, cuesPayload)
        assertTrue(clusterIndex > 0)
        assertTrue(cuesIndex > clusterIndex)

        assertTrue(MkvMetadataHelper.writeComment(file, "First note"))
        assertEquals("First note", MkvMetadataHelper.readComment(file))

        assertTrue(MkvMetadataHelper.writeComment(file, "Updated note — UTF-8: Привет / 日本語 / 🎬"))
        assertEquals("Updated note — UTF-8: Привет / 日本語 / 🎬", MkvMetadataHelper.readComment(file))

        // Clearing removes COMMENT tag while keeping Clusters and Cues intact.
        assertTrue(MkvMetadataHelper.writeComment(file, null))
        assertNull(MkvMetadataHelper.readComment(file))

        val afterClear = file.readBytes()
        assertEquals(clusterIndex, indexOfBytes(afterClear, clusterPayload))
        assertEquals(cuesIndex, indexOfBytes(afterClear, cuesPayload))
    }

    @Test
    fun preClusterVoidReusedWithoutMovingClustersIncludingOneByteGapWidening() {
        val file = tempFolder.newFile("pre_void.mkv")
        val clusterPayload = ByteArray(512) { (it * 3).toByte() }

        // Prepare a Tags element whose size + 1 byte equals the pre-Cluster Void size,
        // forcing widenElementSizeVint to absorb the 1-byte unrepresentable Void gap.
        val noteText = "A".repeat(40)
        val segmentTargets = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TARGETS,
            EbmlUtils.serializeElement(MkvMetadataHelper.ID_TARGET_TYPE_VALUE, EbmlUtils.encodeUint(50L))
        )
        val expectedTagsBytes = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAGS,
            EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG, segmentTargets + buildSimpleTag("COMMENT", noteText))
        )
        val voidTotalSize = expectedTagsBytes.size + 1L
        val voidElement = EbmlVint.buildVoidElement(voidTotalSize)
        assertEquals(voidTotalSize.toInt(), voidElement.size)

        file.writeBytes(
            buildMkvFile(
                docType = "matroska",
                includeSeekHead = true,
                preClusterElements = listOf(voidElement),
                clusterPayload = clusterPayload,
                cuesPayload = byteArrayOf(0x11, 0x22, 0x33),
            )
        )

        val sizeBeforeWrite = file.length()
        val clusterOffsetBefore = indexOfBytes(file.readBytes(), clusterPayload)

        assertTrue(MkvMetadataHelper.writeComment(file, noteText))
        assertEquals(sizeBeforeWrite, file.length())
        assertEquals(clusterOffsetBefore, indexOfBytes(file.readBytes(), clusterPayload))
        assertEquals(noteText, MkvMetadataHelper.readComment(file))

        // Shorter update in the same pre-Cluster region shrinks in place + leaves a valid Void.
        assertTrue(MkvMetadataHelper.writeComment(file, "Short"))
        assertEquals(sizeBeforeWrite, file.length())
        assertEquals(clusterOffsetBefore, indexOfBytes(file.readBytes(), clusterPayload))
        assertEquals("Short", MkvMetadataHelper.readComment(file))
    }

    @Test
    fun preClusterTagsOverflowRelocatesToEofAndVoidsOldTags() {
        val file = tempFolder.newFile("relocate.mkv")
        val clusterPayload = ByteArray(768) { (it * 7).toByte() }
        val smallTags = buildTagsElement(buildSimpleTag("COMMENT", "Hi"))

        file.writeBytes(
            buildMkvFile(
                docType = "matroska",
                includeSeekHead = true,
                preClusterElements = listOf(smallTags),
                clusterPayload = clusterPayload,
                cuesPayload = null,
            )
        )

        val clusterOffsetBefore = indexOfBytes(file.readBytes(), clusterPayload)
        assertEquals("Hi", MkvMetadataHelper.readComment(file))

        val longNote = "Long comment that overflows the pre-Cluster Tags slot. ".repeat(5)
        assertTrue(MkvMetadataHelper.writeComment(file, longNote))
        assertEquals(longNote, MkvMetadataHelper.readComment(file))
        assertEquals(clusterOffsetBefore, indexOfBytes(file.readBytes(), clusterPayload))

        // Clear all tags after relocation: comment should be null and Cluster stays untouched.
        assertTrue(MkvMetadataHelper.writeComment(file, "   "))
        assertNull(MkvMetadataHelper.readComment(file))
        assertEquals(clusterOffsetBefore, indexOfBytes(file.readBytes(), clusterPayload))
    }

    @Test
    fun preservesTrackTagsAndOtherSegmentTagsAndReadsDescriptionFallback() {
        val file = tempFolder.newFile("preserve_tags.mkv")
        val trackTargets = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TARGETS,
            EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG_TRACK_UID, EbmlUtils.encodeUint(1L))
        )
        val trackSimple = buildSimpleTag("LANGUAGE", "eng")
        val trackTag = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAG,
            trackTargets + trackSimple
        )

        val titleSimple = buildSimpleTag("TITLE", "My Video Title")
        val descriptionSimple = buildSimpleTag("DESCRIPTION", "Legacy description")
        val segmentTag = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAG,
            titleSimple + descriptionSimple
        )
        val initialTags = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAGS,
            trackTag + segmentTag
        )

        file.writeBytes(
            buildMkvFile(
                docType = "matroska",
                includeSeekHead = true,
                preClusterElements = listOf(initialTags),
                clusterPayload = ByteArray(128) { 0x42 },
                cuesPayload = null,
            )
        )

        // Fallback reads DESCRIPTION when COMMENT is absent.
        assertEquals("Legacy description", MkvMetadataHelper.readComment(file))

        // Writing a COMMENT preserves TITLE and track LANGUAGE tag.
        assertTrue(MkvMetadataHelper.writeComment(file, "New user note"))
        assertEquals("New user note", MkvMetadataHelper.readComment(file))

        val bytesAfterWrite = file.readBytes()
        assertTrue(indexOfBytes(bytesAfterWrite, "My Video Title".toByteArray(Charsets.UTF_8)) > 0)
        assertTrue(indexOfBytes(bytesAfterWrite, "LANGUAGE".toByteArray(Charsets.UTF_8)) > 0)
        assertTrue(indexOfBytes(bytesAfterWrite, "eng".toByteArray(Charsets.UTF_8)) > 0)

        // Clearing COMMENT also clears DESCRIPTION fallback, while preserving TITLE and track LANGUAGE.
        assertTrue(MkvMetadataHelper.writeComment(file, null))
        assertNull(MkvMetadataHelper.readComment(file))

        val bytesAfterClear = file.readBytes()
        assertTrue(indexOfBytes(bytesAfterClear, "My Video Title".toByteArray(Charsets.UTF_8)) > 0)
        assertTrue(indexOfBytes(bytesAfterClear, "LANGUAGE".toByteArray(Charsets.UTF_8)) > 0)
        assertEquals(-1, indexOfBytes(bytesAfterClear, "Legacy description".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun supportsWebmAndUnknownSizeSegment() {
        val file = tempFolder.newFile("sample.webm")
        val ebmlHeader = buildEbmlHeader("webm")
        val infoElement = EbmlUtils.serializeElement(MkvMetadataHelper.ID_INFO, byteArrayOf(0x00, 0x01))
        val tracksElement = EbmlUtils.serializeElement(MkvMetadataHelper.ID_TRACKS, byteArrayOf(0x02, 0x03))
        val clusterElement = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_CLUSTER,
            ByteArray(256) { (it and 0xFF).toByte() }
        )

        // Unknown-size Segment header: ID (4 bytes) + 8-byte all-ones VINT (0x01FFFFFFFFFFFFFF)
        val unknownSizeVint = byteArrayOf(
            0x01,
            0xFF.toByte(),
            0xFF.toByte(),
            0xFF.toByte(),
            0xFF.toByte(),
            0xFF.toByte(),
            0xFF.toByte(),
            0xFF.toByte()
        )
        val unknownSegmentHeader = EbmlUtils.encodeId(MkvMetadataHelper.ID_SEGMENT) + unknownSizeVint

        val raw = ByteArrayOutputStream().apply {
            write(ebmlHeader)
            write(unknownSegmentHeader)
            write(infoElement)
            write(tracksElement)
            write(clusterElement)
        }.toByteArray()
        file.writeBytes(raw)

        assertTrue(MkvMetadataHelper.isMatroska(file))
        assertNull(MkvMetadataHelper.readComment(file))
        assertTrue(MkvMetadataHelper.writeComment(file, "WebM caption"))
        assertEquals("WebM caption", MkvMetadataHelper.readComment(file))
        assertTrue(MkvMetadataHelper.writeComment(file, ""))
        assertNull(MkvMetadataHelper.readComment(file))
    }

    @Test
    fun rejectsNonMatroskaAndCorruptedInputsSafely() {
        val invalidFile = tempFolder.newFile("not_mkv.mkv")
        val garbage = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x66, 0x74, 0x79, 0x70)
        invalidFile.writeBytes(garbage)

        assertFalse(MkvMetadataHelper.isMatroska(invalidFile))
        assertNull(MkvMetadataHelper.readComment(invalidFile))
        assertFalse(MkvMetadataHelper.writeComment(invalidFile, "Note"))
        assertArrayEquals(garbage, invalidFile.readBytes())

        val mp4DocTypeFile = tempFolder.newFile("wrong_doctype.mkv")
        val wrongEbml = buildEbmlHeader("mp42") +
            EbmlUtils.serializeElement(
                MkvMetadataHelper.ID_SEGMENT,
                EbmlUtils.serializeElement(MkvMetadataHelper.ID_INFO, byteArrayOf(0x01))
            )
        mp4DocTypeFile.writeBytes(wrongEbml)

        assertFalse(MkvMetadataHelper.isMatroska(mp4DocTypeFile))
        assertNull(MkvMetadataHelper.readComment(mp4DocTypeFile))
        assertFalse(MkvMetadataHelper.writeComment(mp4DocTypeFile, "Note"))
        assertArrayEquals(wrongEbml, mp4DocTypeFile.readBytes())

        val missing = File(tempFolder.root, "does_not_exist.mkv")
        assertFalse(MkvMetadataHelper.isMatroska(missing))
        assertNull(MkvMetadataHelper.readComment(missing))
        assertFalse(MkvMetadataHelper.writeComment(missing, "Note"))
    }

    private fun buildEbmlHeader(docType: String): ByteArray {
        val docTypeEl = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_DOC_TYPE,
            docType.toByteArray(Charsets.US_ASCII)
        )
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_EBML, docTypeEl)
    }

    private fun buildSimpleTag(name: String, value: String): ByteArray {
        val nameEl = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAG_NAME,
            name.toByteArray(Charsets.UTF_8)
        )
        val stringEl = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_TAG_STRING,
            value.toByteArray(Charsets.UTF_8)
        )
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_SIMPLE_TAG, nameEl + stringEl)
    }

    private fun buildTagsElement(vararg simpleTags: ByteArray): ByteArray {
        val tagPayload = ByteArrayOutputStream().apply {
            simpleTags.forEach { write(it) }
        }.toByteArray()
        val tagElement = EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAG, tagPayload)
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_TAGS, tagElement)
    }

    private fun buildSeekEntry(targetId: Long, position: Long): ByteArray {
        val seekIdEl = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_SEEK_ID,
            EbmlUtils.encodeId(targetId)
        )
        val seekPosEl = EbmlUtils.serializeElement(
            MkvMetadataHelper.ID_SEEK_POSITION,
            EbmlUtils.encodeUint(position)
        )
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_SEEK, seekIdEl + seekPosEl)
    }

    private fun buildMkvFile(
        docType: String,
        includeSeekHead: Boolean,
        preClusterElements: List<ByteArray>,
        clusterPayload: ByteArray,
        cuesPayload: ByteArray?,
    ): ByteArray {
        val infoEl = EbmlUtils.serializeElement(MkvMetadataHelper.ID_INFO, byteArrayOf(0x01, 0x02))
        val tracksEl = EbmlUtils.serializeElement(MkvMetadataHelper.ID_TRACKS, byteArrayOf(0x03, 0x04))
        val clusterEl = EbmlUtils.serializeElement(MkvMetadataHelper.ID_CLUSTER, clusterPayload)
        val cuesEl = cuesPayload?.let { EbmlUtils.serializeElement(MkvMetadataHelper.ID_CUES, it) }

        val segmentBody = ByteArrayOutputStream()
        if (includeSeekHead) {
            val hasPreTags = preClusterElements.any { it.isNotEmpty() && it[0] == 0x12.toByte() }
            val preSize = preClusterElements.sumOf { it.size }.toLong()
            val tagsOffsetInPre = findPreTagsOffset(preClusterElements)
            segmentBody.write(
                buildExactSeekHead(
                    infoSize = infoEl.size.toLong(),
                    tracksSize = tracksEl.size.toLong(),
                    preClusterSize = preSize,
                    tagsOffsetInPre = tagsOffsetInPre,
                    clusterSize = clusterEl.size.toLong(),
                    hasCues = cuesEl != null,
                    includeTags = hasPreTags
                )
            )
        }
        segmentBody.write(infoEl)
        segmentBody.write(tracksEl)
        preClusterElements.forEach { segmentBody.write(it) }
        segmentBody.write(clusterEl)
        cuesEl?.let { segmentBody.write(it) }

        val segmentEl = EbmlUtils.serializeElement(MkvMetadataHelper.ID_SEGMENT, segmentBody.toByteArray())
        return buildEbmlHeader(docType) + segmentEl
    }

    private fun findPreTagsOffset(preClusterElements: List<ByteArray>): Long? {
        var offset = 0L
        for (el in preClusterElements) {
            if (el.isNotEmpty() && el[0] == 0x12.toByte()) {
                return offset
            }
            offset += el.size
        }
        return null
    }

    private fun buildExactSeekHead(
        infoSize: Long,
        tracksSize: Long,
        preClusterSize: Long,
        tagsOffsetInPre: Long?,
        clusterSize: Long,
        hasCues: Boolean,
        includeTags: Boolean
    ): ByteArray {
        val placeholderSeek = buildSeekHeadFor(
            infoPos = 0x10000L,
            tracksPos = 0x10000L,
            tagsPos = 0x10000L,
            cuesPos = if (hasCues) 0x10000L else null,
            includeTags = includeTags,
        )
        val infoPos = placeholderSeek.size.toLong()
        val tracksPos = infoPos + infoSize
        val preStart = tracksPos + tracksSize
        val tagsPos = tagsOffsetInPre?.let { preStart + it }
        val cuesPos = if (hasCues) preStart + preClusterSize + clusterSize else null
        val realSeek = buildSeekHeadFor(
            infoPos = infoPos,
            tracksPos = tracksPos,
            tagsPos = tagsPos ?: 0L,
            cuesPos = cuesPos,
            includeTags = tagsPos != null,
        )
        val diff = placeholderSeek.size - realSeek.size
        if (diff >= 2) {
            return realSeek + EbmlVint.buildVoidElement(diff.toLong())
        }
        return buildSeekHeadFor(
            infoPos = infoPos - diff,
            tracksPos = tracksPos - diff,
            tagsPos = tagsPos?.let { it - diff } ?: 0L,
            cuesPos = cuesPos?.let { it - diff },
            includeTags = tagsPos != null,
        )
    }

    private fun buildSeekHeadFor(
        infoPos: Long,
        tracksPos: Long,
        tagsPos: Long,
        cuesPos: Long?,
        includeTags: Boolean,
    ): ByteArray {
        val entries = ByteArrayOutputStream().apply {
            write(buildSeekEntry(MkvMetadataHelper.ID_INFO, infoPos))
            write(buildSeekEntry(MkvMetadataHelper.ID_TRACKS, tracksPos))
            if (includeTags) {
                write(buildSeekEntry(MkvMetadataHelper.ID_TAGS, tagsPos))
            }
            if (cuesPos != null) {
                write(buildSeekEntry(MkvMetadataHelper.ID_CUES, cuesPos))
            }
        }.toByteArray()
        return EbmlUtils.serializeElement(MkvMetadataHelper.ID_SEEK_HEAD, entries)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        for (i in 0..(haystack.size - needle.size)) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
