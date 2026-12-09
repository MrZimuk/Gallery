package org.fossify.gallery.helpers

import android.content.Context
import android.net.Uri
import android.system.Os
import android.util.LruCache
import org.fossify.commons.extensions.getDocumentFile
import org.fossify.commons.extensions.getFileUrisFromFileDirItems
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getMimeTypeFromUri
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.needsStupidWritePermissions
import org.fossify.commons.extensions.toFileDirItem
import org.fossify.commons.extensions.updateLastModified
import org.fossify.gallery.activities.MediaActivity
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.extensions.readExifUserComment
import org.fossify.gallery.extensions.writeExifUserComment
import org.fossify.gallery.models.Medium
import java.io.File
import java.io.FileDescriptor
import java.util.Locale
import java.util.concurrent.Executors

@Suppress("TooGenericExceptionCaught")
object MediaNoteHelper {
    private const val CACHE_MAX_ENTRIES = 4096
    private const val EMPTY_SENTINEL = ""

    private val SUPPORTED_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    private val SUPPORTED_JXL_EXTENSIONS = setOf("jxl")
    private val SUPPORTED_VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "mkv", "webm")
    private val SUPPORTED_IMAGE_MIMES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
    private val SUPPORTED_JXL_MIMES = setOf("image/jxl")
    private val SUPPORTED_VIDEO_MIMES = setOf(
        "video/mp4",
        "video/quicktime",
        "video/3gpp",
        "video/x-m4v",
        "video/x-matroska",
        "video/matroska",
        "video/webm"
    )

    private val noteCache = object : LruCache<String, String>(CACHE_MAX_ENTRIES) {}
    private val noteCheckExecutor = Executors.newFixedThreadPool(2)

    data class WriteResult(
        val success: Boolean,
        val newSize: Long = 0L,
        val errorMessage: String? = null
    )

    fun isSupportedImage(context: Context, pathOrUri: String): Boolean =
        matchesFormat(context, pathOrUri, SUPPORTED_IMAGE_EXTENSIONS, SUPPORTED_IMAGE_MIMES)

    fun isSupportedJxl(context: Context, pathOrUri: String): Boolean =
        matchesFormat(context, pathOrUri, SUPPORTED_JXL_EXTENSIONS, SUPPORTED_JXL_MIMES)

    fun isSupportedVideo(context: Context, pathOrUri: String): Boolean =
        matchesFormat(context, pathOrUri, SUPPORTED_VIDEO_EXTENSIONS, SUPPORTED_VIDEO_MIMES)

    fun isNoteIgnored(context: Context, pathOrUri: String): Boolean {
        if (context.config.noteIgnoredFolders.isEmpty() || pathOrUri.isEmpty()) return false
        val localPath = if (pathOrUri.startsWith("content://")) {
            MediaNoteIo.resolveLocalPath(context, pathOrUri) ?: return false
        } else {
            pathOrUri
        }
        return context.config.isPathNoteIgnored(localPath)
    }

    fun isSupported(context: Context, pathOrUri: String): Boolean =
        !isNoteIgnored(context, pathOrUri) && (
            isSupportedImage(context, pathOrUri) ||
                isSupportedJxl(context, pathOrUri) ||
                isSupportedVideo(context, pathOrUri)
            )

    private fun matchesFormat(
        context: Context,
        pathOrUri: String,
        extensions: Set<String>,
        mimes: Set<String>
    ): Boolean {
        val ext = pathOrUri.getFilenameFromPath().substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in extensions) return true
        return pathOrUri.startsWith("content://") &&
            context.getMimeTypeFromUri(Uri.parse(pathOrUri)).lowercase(Locale.US) in mimes
    }

    fun getCachedHasNote(medium: Medium): Boolean? {
        val key = "${medium.path}|${medium.modified}|${medium.size}"
        val cached = synchronized(noteCache) { noteCache.get(key) } ?: return null
        return cached.isNotEmpty()
    }

    fun checkHasNoteAsync(context: Context, medium: Medium, onResult: (hasNote: Boolean) -> Unit) {
        noteCheckExecutor.execute {
            val note = readNote(context, medium.path, medium.modified, medium.size)
            onResult(!note.isNullOrBlank())
        }
    }

    fun readNote(
        context: Context,
        pathOrUri: String,
        modified: Long = 0L,
        size: Long = 0L,
        bypassCache: Boolean = false
    ): String? {
        if (!isSupported(context, pathOrUri)) return null

        val (sigMod, sigSize) = MediaNoteIo.resolveSignature(pathOrUri, modified, size)
        val cacheKey = "$pathOrUri|$sigMod|$sigSize"
        if (!bypassCache && (sigMod > 0L || sigSize > 0L)) {
            val cached = synchronized(noteCache) { noteCache.get(cacheKey) }
            if (cached != null) return cached.ifEmpty { null }
        }

        val note = MediaNoteIo.readFromFile(context, pathOrUri)?.takeIf { it.isNotBlank() }
        if (sigMod > 0L || sigSize > 0L) {
            synchronized(noteCache) { noteCache.put(cacheKey, note ?: EMPTY_SENTINEL) }
        }
        return note
    }

    fun writeNote(context: Context, pathOrUri: String, note: String?): WriteResult {
        if (!isSupported(context, pathOrUri)) {
            return WriteResult(success = false, errorMessage = "Unsupported file format")
        }

        val normalizedNote = note?.trimEnd()?.takeIf { it.isNotBlank() }
        val resolvedPath = MediaNoteIo.resolveLocalPath(context, pathOrUri)
        val targetFile = resolvedPath?.let { File(it) }?.takeIf { it.exists() && it.isFile }
        val oldLastModified = targetFile?.lastModified() ?: 0L
        val oldSize = targetFile?.length() ?: 0L

        return try {
            val wrote = MediaNoteIo.writeToFile(context, pathOrUri, targetFile, normalizedNote)
            if (!wrote) {
                WriteResult(success = false)
            } else {
                MediaNoteIo.restoreTimestampAndSyncSize(
                    context = context,
                    pathOrUri = pathOrUri,
                    resolvedPath = resolvedPath,
                    targetFile = targetFile,
                    oldLastModified = oldLastModified,
                    oldSize = oldSize,
                    normalizedNote = normalizedNote,
                    cache = noteCache
                )
            }
        } catch (e: Exception) {
            WriteResult(success = false, errorMessage = e.localizedMessage)
        }
    }
}

@Suppress("TooGenericExceptionCaught")
private object MediaNoteIo {
    private const val EMPTY_SENTINEL = ""

    private class FdBoxChannel(private val fd: FileDescriptor) : SeekableBoxChannel {
        override fun size(): Long = Os.fstat(fd).st_size

        override fun readAt(offset: Long, buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val read = Os.pread(fd, buffer, total, buffer.size - total, offset + total)
                if (read <= 0) break
                total += read
            }
            return total
        }

        override fun writeAt(offset: Long, buffer: ByteArray) {
            var total = 0
            while (total < buffer.size) {
                val written = Os.pwrite(fd, buffer, total, buffer.size - total, offset + total)
                if (written <= 0) break
                total += written
            }
        }

        override fun truncate(size: Long) {
            Os.ftruncate(fd, size)
        }

        override fun force() {
            Os.fsync(fd)
        }
    }

    fun resolveLocalPath(context: Context, pathOrUri: String): String? {
        return if (pathOrUri.startsWith("content://")) {
            context.getRealPathFromURI(Uri.parse(pathOrUri))
        } else {
            pathOrUri
        }
    }

    fun resolveSignature(pathOrUri: String, modified: Long, size: Long): Pair<Long, Long> {
        if ((modified > 0L && size > 0L) || pathOrUri.startsWith("content://")) return modified to size
        val file = File(pathOrUri)
        if (!file.exists()) return modified to size
        val actualMod = if (modified > 0L) modified else file.lastModified()
        val actualSize = if (size > 0L) size else file.length()
        return actualMod to actualSize
    }

    fun readFromFile(context: Context, pathOrUri: String): String? {
        return when {
            MediaNoteHelper.isSupportedImage(context, pathOrUri) -> context.readExifUserComment(pathOrUri)
            MediaNoteHelper.isSupportedJxl(context, pathOrUri) -> readBoxComment(context, pathOrUri) { target ->
                if (target is File) {
                    JxlMetadataHelper.readComment(target)
                } else {
                    JxlMetadataHelper.readComment(target as SeekableBoxChannel)
                }
            }
            MediaNoteHelper.isSupportedVideo(context, pathOrUri) -> readBoxComment(context, pathOrUri) { target ->
                readVideoComment(target)
            }
            else -> null
        }
    }

    private fun readBoxComment(context: Context, pathOrUri: String, reader: (Any) -> String?): String? {
        if (!pathOrUri.startsWith("content://")) return reader(File(pathOrUri))
        val realPath = context.getRealPathFromURI(Uri.parse(pathOrUri))
        if (!realPath.isNullOrEmpty() && File(realPath).canRead()) return reader(File(realPath))
        return try {
            context.contentResolver.openFileDescriptor(Uri.parse(pathOrUri), "r")?.use { pfd ->
                reader(FdBoxChannel(pfd.fileDescriptor))
            }
        } catch (_: Exception) {
            null
        }
    }

    fun writeToFile(
        context: Context,
        pathOrUri: String,
        targetFile: File?,
        normalizedNote: String?
    ): Boolean {
        return when {
            MediaNoteHelper.isSupportedImage(context, pathOrUri) -> {
                writeImage(context, pathOrUri, targetFile, normalizedNote)
            }
            MediaNoteHelper.isSupportedJxl(context, pathOrUri) -> writeBoxComment(context, pathOrUri, targetFile) {
                val tempDir = context.cacheDir
                if (it is File) {
                    JxlMetadataHelper.writeComment(it, normalizedNote, tempDir)
                } else {
                    JxlMetadataHelper.writeComment(it as SeekableBoxChannel, normalizedNote, tempDir)
                }
            }
            MediaNoteHelper.isSupportedVideo(context, pathOrUri) -> writeBoxComment(context, pathOrUri, targetFile) {
                writeVideoComment(it, normalizedNote)
            }
            else -> false
        }
    }

    private fun writeImage(
        context: Context,
        pathOrUri: String,
        targetFile: File?,
        normalizedNote: String?
    ): Boolean {
        if (targetFile != null && targetFile.canWrite()) {
            return context.writeExifUserComment(targetFile.absolutePath, normalizedNote)
        }
        val writableUri = resolveWritableUri(context, pathOrUri) ?: return false
        return context.writeExifUserComment(writableUri.toString(), normalizedNote)
    }

    private fun writeBoxComment(
        context: Context,
        pathOrUri: String,
        targetFile: File?,
        writer: (Any) -> Boolean
    ): Boolean {
        if (targetFile != null && targetFile.canWrite()) return writer(targetFile)
        val writableUri = resolveWritableUri(context, pathOrUri) ?: return false
        return context.contentResolver.openFileDescriptor(writableUri, "rw")?.use { pfd ->
            writer(FdBoxChannel(pfd.fileDescriptor))
        } ?: false
    }

    private fun resolveWritableUri(context: Context, pathOrUri: String): Uri? {
        if (pathOrUri.startsWith("content://")) return Uri.parse(pathOrUri)
        if (context.needsStupidWritePermissions(pathOrUri)) {
            context.getDocumentFile(pathOrUri)?.uri?.let { return it }
        }
        val file = File(pathOrUri)
        return context.getFileUrisFromFileDirItems(arrayListOf(file.toFileDirItem(context))).firstOrNull()
            ?: Uri.fromFile(file)
    }

    @Suppress("LongParameterList")
    fun restoreTimestampAndSyncSize(
        context: Context,
        pathOrUri: String,
        resolvedPath: String?,
        targetFile: File?,
        oldLastModified: Long,
        oldSize: Long,
        normalizedNote: String?,
        cache: LruCache<String, String>
    ): MediaNoteHelper.WriteResult {
        if (targetFile != null && oldLastModified > 0L) {
            targetFile.setLastModified(oldLastModified)
            try {
                context.updateLastModified(targetFile.absolutePath, oldLastModified)
            } catch (_: Exception) {
            }
        }

        val newSize = targetFile?.length() ?: oldSize
        synchronized(cache) {
            cache.remove("$pathOrUri|$oldLastModified|$oldSize")
            cache.put("$pathOrUri|$oldLastModified|$newSize", normalizedNote ?: EMPTY_SENTINEL)
            if (resolvedPath != null && resolvedPath != pathOrUri) {
                cache.remove("$resolvedPath|$oldLastModified|$oldSize")
                cache.put("$resolvedPath|$oldLastModified|$newSize", normalizedNote ?: EMPTY_SENTINEL)
            }
        }

        if (targetFile != null && newSize > 0L) {
            updateInMemoryAndDbSize(context, targetFile.absolutePath, newSize)
        }
        return MediaNoteHelper.WriteResult(success = true, newSize = newSize)
    }

    private fun updateInMemoryAndDbSize(context: Context, path: String, newSize: Long) {
        try {
            context.mediaDB.updateSize(path, newSize)
        } catch (_: Exception) {
        }
        MediaActivity.mMedia.forEach { item ->
            if (item is Medium && item.path.equals(path, ignoreCase = true)) {
                item.size = newSize
            }
        }
        ShowAllCache.updateSize(path, newSize)
    }
}

private fun readVideoComment(target: Any): String? {
    return if (target is File) {
        if (MkvMetadataHelper.isMatroska(target)) {
            MkvMetadataHelper.readComment(target)
        } else {
            Mp4MetadataHelper.readComment(target)
        }
    } else {
        val channel = target as SeekableBoxChannel
        if (MkvMetadataHelper.isMatroska(channel)) {
            MkvMetadataHelper.readComment(channel)
        } else {
            Mp4MetadataHelper.readComment(channel)
        }
    }
}

private fun writeVideoComment(target: Any, normalizedNote: String?): Boolean {
    return if (target is File) {
        if (MkvMetadataHelper.isMatroska(target)) {
            MkvMetadataHelper.writeComment(target, normalizedNote)
        } else {
            Mp4MetadataHelper.writeComment(target, normalizedNote)
        }
    } else {
        val channel = target as SeekableBoxChannel
        if (MkvMetadataHelper.isMatroska(channel)) {
            MkvMetadataHelper.writeComment(channel, normalizedNote)
        } else {
            Mp4MetadataHelper.writeComment(channel, normalizedNote)
        }
    }
}
