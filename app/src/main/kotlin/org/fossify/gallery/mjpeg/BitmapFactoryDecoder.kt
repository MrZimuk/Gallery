package org.fossify.gallery.mjpeg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@OptIn(UnstableApi::class)
@Suppress("TooManyFunctions")
class BitmapFactoryDecoder(
    private val widthHint: Int = Format.NO_VALUE,
    private val heightHint: Int = Format.NO_VALUE
) : Decoder<DecoderInputBuffer, BitmapDecoderOutputBuffer, DecoderException> {

    companion object {
        private const val TAG = "BitmapFactoryDecoder"
        private const val BYTES_PER_PIXEL_ARGB_8888 = 4L
        private const val TARGET_BITMAP_POOL_BYTES = 64L * 1024L * 1024L
        private const val MIN_BUFFER_COUNT = 2
        private const val MAX_WORKERS = 4
        private const val MIN_WORKERS = 2
        private const val DEFAULT_BUFFER_COUNT = 6
        private const val EXTRA_BUFFERS_OVER_WORKERS = 2

        private fun computeWorkerAndBufferCounts(width: Int, height: Int): Pair<Int, Int> {
            val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val maxWorkersByCpu = (cpuCores / 2).coerceIn(MIN_WORKERS, MAX_WORKERS)
            if (width <= 0 || height <= 0) {
                return maxWorkersByCpu to maxOf(DEFAULT_BUFFER_COUNT, maxWorkersByCpu + EXTRA_BUFFERS_OVER_WORKERS)
            }
            val bytesPerBitmap = width.toLong() * height.toLong() * BYTES_PER_PIXEL_ARGB_8888
            if (bytesPerBitmap <= 0L) {
                return maxWorkersByCpu to DEFAULT_BUFFER_COUNT
            }
            val maxBuffersByMem = (TARGET_BITMAP_POOL_BYTES / bytesPerBitmap).toInt()
            val bufferCount = maxBuffersByMem.coerceIn(MIN_BUFFER_COUNT, maxWorkersByCpu + EXTRA_BUFFERS_OVER_WORKERS)
            val workerCount = minOf(maxWorkersByCpu, bufferCount)
            return workerCount to bufferCount
        }
    }

    private class DecodeJob(
        val inputBuffer: DecoderInputBuffer,
        val generation: Int,
        val timeUs: Long,
        val format: Format?,
        val eos: Boolean
    ) {
        var skipped: Boolean = false
        var done: Boolean = false
        var discarded: Boolean = false
        var bitmap: Bitmap? = null
    }

    private class DecodedFrame(
        val bitmap: Bitmap?,
        val fallback: Boolean
    )

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()

    private val workerCount: Int
    private val bufferCount: Int
    private val availableInputBuffers = ArrayDeque<DecoderInputBuffer>()
    private val availableOutputBuffers = ArrayDeque<BitmapDecoderOutputBuffer>()
    private val bitmapPool = ArrayDeque<Bitmap>()
    private val pendingJobs = ArrayDeque<DecodeJob>()
    private val inFlightJobs = ArrayDeque<DecodeJob>()

    private var dequeuedInputBuffer: DecoderInputBuffer? = null
    private var outputStartTimeUs: Long = C.TIME_UNSET
    private var generation: Int = 0
    private var skippedOutputBufferCount: Int = 0
    private var released: Boolean = false

    @Volatile
    private var outputMode: Int = C.VIDEO_OUTPUT_MODE_SURFACE_YUV

    init {
        val (computedWorkers, computedBuffers) = computeWorkerAndBufferCounts(widthHint, heightHint)
        workerCount = computedWorkers
        bufferCount = computedBuffers
        repeat(bufferCount) {
            availableInputBuffers.addLast(DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL))
            availableOutputBuffers.addLast(BitmapDecoderOutputBuffer(::releaseOutputBuffer))
        }
        repeat(workerCount) { index ->
            Thread({ workerLoop() }, "MjpegDecoder-$index").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun setOutputMode(outputMode: Int) {
        this.outputMode = outputMode
    }

    override fun getName(): String = "BitmapFactoryDecoder"

    override fun setOutputStartTimeUs(outputStartTimeUs: Long) {
        lock.withLock {
            this.outputStartTimeUs = outputStartTimeUs
        }
    }

    override fun dequeueInputBuffer(): DecoderInputBuffer? {
        return lock.withLock {
            if (!canDequeueInputLocked()) {
                null
            } else {
                availableInputBuffers.removeFirst().also {
                    it.clear()
                    dequeuedInputBuffer = it
                }
            }
        }
    }

    private fun canDequeueInputLocked(): Boolean {
        return !released &&
            dequeuedInputBuffer == null &&
            availableInputBuffers.isNotEmpty() &&
            inFlightJobs.size < availableOutputBuffers.size
    }

    override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
        lock.withLock {
            check(inputBuffer === dequeuedInputBuffer) { "Queued buffer was not the last dequeued buffer" }
            dequeuedInputBuffer = null
            if (released) {
                inputBuffer.clear()
                availableInputBuffers.addLast(inputBuffer)
                return
            }

            val timeUs = inputBuffer.timeUs
            val eos = inputBuffer.isEndOfStream
            val job = DecodeJob(inputBuffer, generation, timeUs, inputBuffer.format, eos)
            inFlightJobs.addLast(job)

            when {
                eos -> {
                    job.done = true
                    inputBuffer.clear()
                    availableInputBuffers.addLast(inputBuffer)
                }

                !isAtLeastOutputStartTimeUs(timeUs) -> {
                    job.skipped = true
                    job.done = true
                    inputBuffer.clear()
                    availableInputBuffers.addLast(inputBuffer)
                }

                else -> {
                    pendingJobs.addLast(job)
                    notEmpty.signal()
                }
            }
        }
    }

    override fun dequeueOutputBuffer(): BitmapDecoderOutputBuffer? {
        return lock.withLock {
            if (released) return null
            while (inFlightJobs.peekFirst()?.let { it.done && it.skipped } == true) {
                inFlightJobs.removeFirst()
                skippedOutputBufferCount++
            }
            val head = inFlightJobs.peekFirst()
            if (head == null || !head.done || availableOutputBuffers.isEmpty()) {
                return null
            }
            inFlightJobs.removeFirst()
            availableOutputBuffers.removeFirst().also { populateOutputBuffer(it, head) }
        }
    }

    private fun populateOutputBuffer(out: BitmapDecoderOutputBuffer, job: DecodeJob) {
        out.clear()
        out.init(job.timeUs, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null)
        out.skippedOutputBufferCount = skippedOutputBufferCount
        skippedOutputBufferCount = 0

        if (job.eos) {
            out.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
            return
        }

        val bmp = job.bitmap
        job.bitmap = null
        if (bmp == null) {
            out.shouldBeSkipped = true
        } else {
            out.bitmap = bmp
            out.format = job.format
            out.width = bmp.width
            out.height = bmp.height
        }
    }

    private fun releaseOutputBuffer(outputBuffer: BitmapDecoderOutputBuffer, bitmap: Bitmap?) {
        lock.withLock {
            if (!released) {
                if (bitmap != null) {
                    recycleLocked(bitmap)
                }
                outputBuffer.clear()
                outputBuffer.format = null
                availableOutputBuffers.addLast(outputBuffer)
            }
        }
    }

    private fun recycleLocked(bitmap: Bitmap) {
        if (!bitmap.isRecycled && bitmap.isMutable && bitmapPool.size < bufferCount) {
            bitmapPool.addLast(bitmap)
        }
    }

    override fun flush() {
        lock.withLock {
            generation++
            dequeuedInputBuffer?.let {
                it.clear()
                availableInputBuffers.addLast(it)
                dequeuedInputBuffer = null
            }

            while (pendingJobs.isNotEmpty()) {
                val job = pendingJobs.removeFirst()
                job.discarded = true
                job.inputBuffer.clear()
                availableInputBuffers.addLast(job.inputBuffer)
            }

            while (inFlightJobs.isNotEmpty()) {
                val job = inFlightJobs.removeFirst()
                val bmp = job.bitmap
                job.bitmap = null
                if (bmp != null && !released) {
                    recycleLocked(bmp)
                }
                job.discarded = true
            }
            skippedOutputBufferCount = 0
        }
    }

    override fun release() {
        lock.withLock {
            released = true
            generation++
            dequeuedInputBuffer = null
            pendingJobs.clear()
            inFlightJobs.clear()
            bitmapPool.clear()
            availableInputBuffers.clear()
            availableOutputBuffers.clear()
            notEmpty.signalAll()
        }
    }

    private fun isAtLeastOutputStartTimeUs(timeUs: Long): Boolean {
        return outputStartTimeUs == C.TIME_UNSET || timeUs >= outputStartTimeUs
    }

    private fun workerLoop() {
        while (true) {
            val job: DecodeJob
            val candidateBitmap: Bitmap?
            lock.withLock {
                while (!released && pendingJobs.isEmpty()) {
                    try {
                        notEmpty.await()
                    } catch (_: InterruptedException) {
                        if (released) return
                    }
                }
                if (released) return
                job = pendingJobs.removeFirst()
                candidateBitmap = bitmapPool.pollFirst()
            }

            val decoded = decodeJob(job, candidateBitmap)
            finishJob(job, candidateBitmap, decoded)
        }
    }

    private fun finishJob(job: DecodeJob, candidateBitmap: Bitmap?, decoded: DecodedFrame) {
        lock.withLock {
            if (released) return
            job.inputBuffer.clear()
            availableInputBuffers.addLast(job.inputBuffer)

            if (job.discarded || job.generation != generation) {
                if (decoded.bitmap != null) {
                    recycleLocked(decoded.bitmap)
                } else if (candidateBitmap != null && !decoded.fallback) {
                    recycleLocked(candidateBitmap)
                }
                return
            }

            if (decoded.bitmap == null) {
                if (candidateBitmap != null && !decoded.fallback) {
                    recycleLocked(candidateBitmap)
                }
                job.skipped = true
            } else {
                // Only recycle an unused candidate when reuse wasn't rejected for incompatible size/config
                if (candidateBitmap != null && decoded.bitmap !== candidateBitmap && !decoded.fallback) {
                    recycleLocked(candidateBitmap)
                }
                job.bitmap = decoded.bitmap
            }
            job.done = true
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeJob(job: DecodeJob, candidateBitmap: Bitmap?): DecodedFrame {
        val inputData = job.inputBuffer.data ?: return DecodedFrame(null, false)
        val bytes: ByteArray
        val offset: Int
        val length: Int
        if (inputData.hasArray()) {
            bytes = inputData.array()
            offset = inputData.arrayOffset() + inputData.position()
            length = inputData.remaining()
        } else {
            val remaining = inputData.remaining()
            bytes = ByteArray(remaining)
            val pos = inputData.position()
            inputData.get(bytes)
            inputData.position(pos)
            offset = 0
            length = remaining
        }

        if (length <= 0) {
            return DecodedFrame(null, false)
        }

        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
            inBitmap = candidateBitmap
        }

        return decodeWithFallback(bytes, offset, length, opts)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeWithFallback(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        opts: BitmapFactory.Options
    ): DecodedFrame {
        var bitmap: Bitmap? = null
        var fallback = false
        try {
            bitmap = BitmapFactory.decodeByteArray(bytes, offset, length, opts)
            if (bitmap == null && opts.inBitmap != null) {
                // inBitmap reuse can return null on some Android versions without throwing
                fallback = true
                opts.inBitmap = null
                bitmap = BitmapFactory.decodeByteArray(bytes, offset, length, opts)
            }
        } catch (e: IllegalArgumentException) {
            if (opts.inBitmap != null) {
                fallback = true
                Log.w(TAG, "inBitmap reuse failed, retrying with new allocation", e)
                opts.inBitmap = null
                try {
                    bitmap = BitmapFactory.decodeByteArray(bytes, offset, length, opts)
                } catch (e2: Throwable) {
                    Log.w(TAG, "Fallback decode failed", e2)
                }
            } else {
                Log.w(TAG, "decodeByteArray failed with IAE", e)
            }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM decoding frame", e)
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error decoding frame", e)
        }
        return DecodedFrame(bitmap, fallback)
    }
}
