package org.fossify.gallery.helpers

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

interface SeekableBoxChannel {
    fun size(): Long
    fun readAt(offset: Long, buffer: ByteArray): Int
    fun writeAt(offset: Long, buffer: ByteArray)
    fun truncate(size: Long)
    fun force()
}

class FileChannelBoxChannel(private val channel: FileChannel) : SeekableBoxChannel {
    override fun size(): Long = channel.size()

    override fun readAt(offset: Long, buffer: ByteArray): Int {
        val bb = ByteBuffer.wrap(buffer)
        channel.position(offset)
        while (bb.hasRemaining()) {
            val read = channel.read(bb)
            if (read <= 0) break
        }
        return bb.position()
    }

    override fun writeAt(offset: Long, buffer: ByteArray) {
        val bb = ByteBuffer.wrap(buffer)
        channel.position(offset)
        while (bb.hasRemaining()) {
            channel.write(bb)
        }
    }

    override fun truncate(size: Long) {
        channel.truncate(size)
    }

    override fun force() {
        channel.force(true)
    }
}

data class IsoBoxHeader(
    val offset: Long,
    val totalSize: Long,
    val headerSize: Long,
    val type: String
) {
    val payloadOffset: Long get() = offset + headerSize
    val payloadSize: Long get() = totalSize - headerSize
    val endOffset: Long get() = offset + totalSize
}

@Suppress("MagicNumber")
object IsoBoxUtils {
    const val HEADER_SIZE_32 = 8L
    const val HEADER_SIZE_64 = 16L
    const val MAX_32_BIT_SIZE = 0xFFFFFFFFL

    fun scanTopLevelBoxes(channel: SeekableBoxChannel, fileSize: Long): List<IsoBoxHeader>? {
        val boxes = ArrayList<IsoBoxHeader>()
        var offset = 0L
        while (offset < fileSize) {
            val header = readBoxHeader(channel, offset, fileSize)
            if (header == null || header.totalSize < header.headerSize || header.endOffset > fileSize) {
                return null
            }
            boxes.add(header)
            offset = header.endOffset
        }
        return boxes
    }

    fun readBoxHeader(channel: SeekableBoxChannel, offset: Long, limit: Long): IsoBoxHeader? {
        if (offset + HEADER_SIZE_32 > limit) return null
        val headerBytes = ByteArray(HEADER_SIZE_32.toInt())
        if (channel.readAt(offset, headerBytes) < HEADER_SIZE_32.toInt()) return null

        val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        val size32 = buf.int.toLong() and MAX_32_BIT_SIZE
        val typeBytes = ByteArray(4)
        buf.get(typeBytes)
        val type = String(typeBytes, StandardCharsets.ISO_8859_1)

        return resolveBoxHeaderSize(channel, offset, limit, size32, type)
    }

    private fun resolveBoxHeaderSize(
        channel: SeekableBoxChannel,
        offset: Long,
        limit: Long,
        size32: Long,
        type: String
    ): IsoBoxHeader? {
        val headerSize: Long
        val totalSize: Long
        when (size32) {
            0L -> {
                headerSize = HEADER_SIZE_32
                totalSize = limit - offset
            }
            1L -> {
                if (offset + HEADER_SIZE_64 > limit) return null
                val extBytes = ByteArray(8)
                if (channel.readAt(offset + HEADER_SIZE_32, extBytes) < 8) return null
                headerSize = HEADER_SIZE_64
                totalSize = ByteBuffer.wrap(extBytes).order(ByteOrder.BIG_ENDIAN).long
            }
            else -> {
                headerSize = HEADER_SIZE_32
                totalSize = size32
            }
        }
        return if (totalSize >= headerSize) IsoBoxHeader(offset, totalSize, headerSize, type) else null
    }

    fun readRange(channel: SeekableBoxChannel, offset: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        channel.readAt(offset, buf)
        return buf
    }

    fun buildBoxHeaderBytes(type: String, payloadSize: Long): ByteArray {
        val typeBytes = type.toByteArray(StandardCharsets.ISO_8859_1)
        val total32 = HEADER_SIZE_32 + payloadSize
        return if (total32 <= MAX_32_BIT_SIZE) {
            ByteBuffer.allocate(HEADER_SIZE_32.toInt()).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(total32.toInt())
                put(typeBytes, 0, 4)
            }.array()
        } else {
            val total64 = HEADER_SIZE_64 + payloadSize
            ByteBuffer.allocate(HEADER_SIZE_64.toInt()).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(1)
                put(typeBytes, 0, 4)
                putLong(total64)
            }.array()
        }
    }
}
