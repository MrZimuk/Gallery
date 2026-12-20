package org.fossify.gallery.helpers

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import android.provider.MediaStore.Files
import android.provider.MediaStore.Images
import android.text.format.DateFormat
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.gallery.R
import org.fossify.gallery.extensions.*
import org.fossify.gallery.models.Directory
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import org.fossify.gallery.models.ThumbnailSection
import java.io.File
import java.util.Calendar
import java.util.Locale
private const val PARENT_CACHE_INITIAL_CAPACITY = 1024
private const val TIMESTAMP_SAFETY_MARGIN_SECONDS = 60L
private const val MAX_FOLDER_DEPTH = 3
private const val MAX_SUBDIRS_TO_TRAVERSE = 100

data class MediaStoreFolderSummary(

    val folderCounts: HashMap<String, Int>,
    val folderCanonicalPaths: HashMap<String, String>,
    val folderMaxDateModified: HashMap<String, Long> = HashMap(),
    val folderMaxDateTaken: HashMap<String, Long> = HashMap()
)

class MediaFetcher(val context: Context) {
    var shouldStop = false

    // on Android 11 we fetch all files at once from MediaStore and have it split by folder, use it if available
    fun getFilesFrom(
        curPath: String, isPickImage: Boolean, isPickVideo: Boolean, getProperDateTaken: Boolean, getProperLastModified: Boolean,
        getProperFileSize: Boolean, favoritePaths: ArrayList<String>, getVideoDurations: Boolean,
        lastModifieds: HashMap<String, Long>, dateTakens: HashMap<String, Long>, android11Files: HashMap<String, ArrayList<Medium>>?
    ): ArrayList<Medium> {
        val filterMedia = context.config.filterMedia
        if (filterMedia == 0) {
            return ArrayList()
        }

        val curMedia = ArrayList<Medium>()
        if (context.isPathOnOTG(curPath)) {
            if (context.hasOTGConnected()) {
                val newMedia = getMediaOnOTG(curPath, isPickImage, isPickVideo, filterMedia, favoritePaths, getVideoDurations)
                curMedia.addAll(newMedia)
            }
        } else {
            if (curPath != FAVORITES && curPath != RECYCLE_BIN && isRPlus() && !isExternalStorageManager()) {
                if (android11Files?.containsKey(curPath.lowercase(Locale.getDefault())) == true) {
                    curMedia.addAll(android11Files[curPath.lowercase(Locale.getDefault())]!!)
                } else if (android11Files == null) {
                    val files = getAndroid11FolderMedia(isPickImage, isPickVideo, favoritePaths, false, getProperDateTaken, dateTakens)
                    if (files.containsKey(curPath.lowercase(Locale.getDefault()))) {
                        curMedia.addAll(files[curPath.lowercase(Locale.getDefault())]!!)
                    }
                }
            }

            if (curMedia.isEmpty()) {
                val newMedia = getMediaInFolder(
                    curPath, isPickImage, isPickVideo, filterMedia, getProperDateTaken, getProperLastModified, getProperFileSize,
                    favoritePaths, getVideoDurations, lastModifieds, dateTakens
                )

                if (curPath == FAVORITES && isRPlus() && !isExternalStorageManager()) {
                    val files = getAndroid11FolderMedia(
                        isPickImage = isPickImage,
                        isPickVideo = isPickVideo,
                        favoritePaths = favoritePaths,
                        getFavoritePathsOnly = true,
                        getProperDateTaken = getProperDateTaken,
                        dateTakens = dateTakens
                    )
                    newMedia.forEach { newMedium ->
                        for ((folder, media) in files) {
                            media.forEach { medium ->
                                if (medium.path == newMedium.path) {
                                    newMedium.size = medium.size
                                }
                            }
                        }
                    }
                }
                curMedia.addAll(newMedia)
            }
        }

        sortMedia(curMedia, context.config.getFolderSorting(curPath))
        return curMedia
    }

    private fun resolveNormParent(
        parent: String,
        parentToNormParent: HashMap<String, String>,
        folderCanonicalPaths: HashMap<String, String>
    ): String {
        return parentToNormParent.getOrPut(parent) {
            val norm = parent.getDistinctPath()
            if (!folderCanonicalPaths.containsKey(norm)) {
                folderCanonicalPaths[norm] = parent
            }
            norm
        }
    }

    private fun flushParentCount(
        normParent: String?,
        count: Int,
        folderCounts: HashMap<String, Int>
    ) {
        if (normParent != null && count > 0) {
            folderCounts[normParent] = (folderCounts[normParent] ?: 0) + count
        }
    }

    private fun updateFolderSummaryDates(
        normParent: String,
        dateModified: Long,
        dateTaken: Long,
        folderMaxDateModified: HashMap<String, Long>,
        folderMaxDateTaken: HashMap<String, Long>
    ) {
        if (dateModified > (folderMaxDateModified[normParent] ?: 0L)) {
            folderMaxDateModified[normParent] = dateModified
        }
        if (dateTaken > (folderMaxDateTaken[normParent] ?: 0L)) {
            folderMaxDateTaken[normParent] = dateTaken
        }
    }

    private fun parseMediaStoreSummaryCursor(
        cursor: Cursor,
        folderCounts: HashMap<String, Int>,
        folderCanonicalPaths: HashMap<String, String>,
        folderMaxDateModified: HashMap<String, Long>,
        folderMaxDateTaken: HashMap<String, Long>
    ) {
        val dataIndex = cursor.getColumnIndex(Images.Media.DATA)
        val dateModifiedIndex = cursor.getColumnIndex(Images.Media.DATE_MODIFIED)
        val dateTakenIndex = cursor.getColumnIndex(Images.Media.DATE_TAKEN)
        if (dataIndex == -1) return

        val parentToNormParent = HashMap<String, String>(PARENT_CACHE_INITIAL_CAPACITY)
        var lastParent: String? = null
        var lastNormParent: String? = null
        var lastCount = 0

        while (!shouldStop && cursor.moveToNext()) {
            val path = cursor.getString(dataIndex)
            val lastSlash = path?.lastIndexOf('/') ?: -1
            if (path == null || lastSlash <= 0) {
                continue
            }

            val dateModified = if (dateModifiedIndex != -1) cursor.getLong(dateModifiedIndex) * 1000L else 0L
            val dateTaken = if (dateTakenIndex != -1) cursor.getLong(dateTakenIndex) else 0L

            val isSameParent = lastParent != null &&
                lastSlash == lastParent.length &&
                path.startsWith(lastParent)
            val normParent = if (isSameParent) {
                lastCount++
                lastNormParent!!
            } else {
                flushParentCount(lastNormParent, lastCount, folderCounts)
                val parent = path.substring(0, lastSlash)
                lastParent = parent
                val resolved = resolveNormParent(parent, parentToNormParent, folderCanonicalPaths)
                lastNormParent = resolved
                lastCount = 1
                resolved
            }

            updateFolderSummaryDates(normParent, dateModified, dateTaken, folderMaxDateModified, folderMaxDateTaken)
        }

        if (!shouldStop) {
            flushParentCount(lastNormParent, lastCount, folderCounts)
        }
    }

    private fun checkSpecialFoldersForMedia(
        folderCounts: HashMap<String, Int>,
        folderCanonicalPaths: HashMap<String, String>
    ) {
        val specialFolders = ArrayList<String>(context.config.includedFolders)
        specialFolders.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).toString())
        specialFolders.add("${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)}/Camera")
        specialFolders.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).toString())
        specialFolders.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).toString())
        specialFolders.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES).toString())

        for (path in specialFolders) {
            val norm = path.getDistinctPath()
            if (folderCounts.containsKey(norm)) continue
            val dir = File(path)
            if (!dir.isDirectory) continue
            val hasMedia = dir.listFiles()?.any { it.isFile && it.isMediaFile() } == true
            if (hasMedia) {
                folderCounts[norm] = -1
                folderCanonicalPaths[norm] = path
            }
        }
    }

    private fun parseRecentChangesCursor(
        cursor: Cursor,
        folderPaths: HashSet<String>,
        initialMaxId: Long
    ): Long {
        var maxId = initialMaxId
        val idIndex = cursor.getColumnIndex(Images.Media._ID)
        val dataIndex = cursor.getColumnIndex(Images.Media.DATA)
        while (!shouldStop && cursor.moveToNext()) {
            if (idIndex != -1) {
                val rowId = cursor.getLong(idIndex)
                if (rowId > maxId) {
                    maxId = rowId
                }
            }
            if (dataIndex != -1) {
                val path = cursor.getString(dataIndex)
                val lastSlash = path?.lastIndexOf('/') ?: -1
                if (lastSlash > 0) {
                    folderPaths.add(path!!.substring(0, lastSlash))
                }
            }
        }
        return maxId
    }

    fun getRecentFolderChanges(sinceId: Long, sinceTimestamp: Long): Pair<Set<String>, Long> {
        val folderPaths = HashSet<String>()
        var maxId = sinceId
        if (sinceId <= 0L) {
            return Pair(folderPaths, maxId)
        }

        val uri = Files.getContentUri("external")
        val projection = arrayOf(Images.Media._ID, Images.Media.DATA, Images.Media.DATE_MODIFIED)
        val filterSelection = getSelectionQuery(context.config.filterMedia)
        val effectiveTimestamp = if (sinceTimestamp > TIMESTAMP_SAFETY_MARGIN_SECONDS) {
            sinceTimestamp - TIMESTAMP_SAFETY_MARGIN_SECONDS
        } else {
            0L
        }
        val timeCondition = if (effectiveTimestamp > 0L) {
            " OR ${Images.Media.DATE_MODIFIED} > $effectiveTimestamp"
        } else {
            ""
        }
        val idCondition = "(${Images.Media._ID} > $sinceId$timeCondition)"
        val selection = if (filterSelection.isNotEmpty()) {
            "$idCondition AND ($filterSelection)"
        } else {
            idCondition
        }

        try {
            val cursor = context.contentResolver.query(uri, projection, selection, null, null)
            cursor?.use {
                maxId = parseRecentChangesCursor(it, folderPaths, maxId)
            }
        } catch (ignored: Exception) {
        }

        return Pair(folderPaths, maxId)
    }

    fun getMediaStoreFolderSummary(): MediaStoreFolderSummary {
        val folderCounts = HashMap<String, Int>()
        val folderCanonicalPaths = HashMap<String, String>()
        val folderMaxDateModified = HashMap<String, Long>()
        val folderMaxDateTaken = HashMap<String, Long>()
        val filterMedia = context.config.filterMedia
        val uri = Files.getContentUri("external")
        val projection = arrayOf(
            Images.Media.DATA,
            Images.Media.DATE_MODIFIED,
            Images.Media.DATE_TAKEN
        )
        val selection = getSelectionQuery(filterMedia).ifEmpty { null }

        try {
            val cursor = context.contentResolver.query(uri, projection, selection, null, null)
            cursor?.use {
                parseMediaStoreSummaryCursor(
                    cursor = it,
                    folderCounts = folderCounts,
                    folderCanonicalPaths = folderCanonicalPaths,
                    folderMaxDateModified = folderMaxDateModified,
                    folderMaxDateTaken = folderMaxDateTaken
                )
            }
        } catch (ignored: Exception) {
        }

        try {
            checkSpecialFoldersForMedia(folderCounts, folderCanonicalPaths)
        } catch (ignored: Exception) {
        }

        return MediaStoreFolderSummary(
            folderCounts = folderCounts,
            folderCanonicalPaths = folderCanonicalPaths,
            folderMaxDateModified = folderMaxDateModified,
            folderMaxDateTaken = folderMaxDateTaken
        )
    }

    fun getFoldersToScan(knownFolders: Collection<String>? = null): ArrayList<String> {

        return try {
            val summary = getMediaStoreFolderSummary()
            val folders = LinkedHashSet<String>()
            folders.addAll(summary.folderCanonicalPaths.values)

            val config = context.config
            folders.addAll(config.includedFolders)

            val rootPaths = listOf(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            )
            for (root in rootPaths) {
                collectDiskFolders(root, MAX_FOLDER_DEPTH, folders)
            }
            val shouldShowHidden = config.shouldShowHidden
            val excludedPaths = if (config.temporarilyShowExcluded) {
                HashSet()
            } else {
                config.excludedFolders
            }
            val includedPaths = config.includedFolders

            if (knownFolders != null && knownFolders.isNotEmpty()) {
                val knownSet = knownFolders.mapTo(HashSet()) { it.getDistinctPath() }
                folders.removeAll { knownSet.contains(it.getDistinctPath()) }
            }

            val folderNoMediaStatuses = HashMap<String, Boolean>()
            val noMediaFolders = context.getNoMediaFoldersSync()
            noMediaFolders.forEach { folder ->
                folderNoMediaStatuses["$folder/$NOMEDIA"] = true
            }

            folders.filter {
                it.shouldFolderBeVisible(excludedPaths, includedPaths, shouldShowHidden, folderNoMediaStatuses) { path, hasNoMedia ->
                    folderNoMediaStatuses[path] = hasNoMedia
                }
            }.toMutableList() as ArrayList<String>
        } catch (e: Exception) {
            ArrayList()
        }
    }


    private fun getSelectionQuery(filterMedia: Int): String {
        val query = StringBuilder()
        val getImages = filterMedia and (TYPE_IMAGES or TYPE_GIFS or TYPE_PORTRAITS) != 0
        val getVideos = filterMedia and TYPE_VIDEOS != 0

        if (getImages && getVideos) {
            val imgType = Files.FileColumns.MEDIA_TYPE_IMAGE
            val vidType = Files.FileColumns.MEDIA_TYPE_VIDEO
            query.append("(${Files.FileColumns.MEDIA_TYPE} = $imgType OR ${Files.FileColumns.MEDIA_TYPE} = $vidType)")
        } else if (getImages) {
            query.append("${Files.FileColumns.MEDIA_TYPE} = ${Files.FileColumns.MEDIA_TYPE_IMAGE}")
        } else if (getVideos) {
            query.append("${Files.FileColumns.MEDIA_TYPE} = ${Files.FileColumns.MEDIA_TYPE_VIDEO}")
        }

        if (filterMedia and TYPE_RAWS != 0 || filterMedia and TYPE_SVGS != 0) {
            if (query.isNotEmpty()) {
                query.insert(0, "(")
                query.append(" OR ${Images.Media.MIME_TYPE} LIKE 'image/%')")
            } else {
                query.append("${Images.Media.MIME_TYPE} LIKE 'image/%'")
            }
        }

        return query.toString()
    }



    private fun getMediaInFolder(
        folder: String, isPickImage: Boolean, isPickVideo: Boolean, filterMedia: Int, getProperDateTaken: Boolean,
        getProperLastModified: Boolean, getProperFileSize: Boolean, favoritePaths: ArrayList<String>,
        getVideoDurations: Boolean, lastModifieds: HashMap<String, Long>, dateTakens: HashMap<String, Long>
    ): ArrayList<Medium> {
        val media = ArrayList<Medium>()
        val favoriteSet = favoritePaths.toHashSet()
        val isRecycleBin = folder == RECYCLE_BIN
        val deletedMedia = if (isRecycleBin) {
            context.getUpdatedDeletedMedia()
        } else {
            ArrayList()
        }

        val config = context.config
        val checkProperFileSize = getProperFileSize || config.fileLoadingPriority == PRIORITY_COMPROMISE
        val checkFileExistence = config.fileLoadingPriority == PRIORITY_VALIDITY
        val showHidden = config.shouldShowHidden
        val showPortraits = filterMedia and TYPE_PORTRAITS != 0
        val fileSizes = if (checkProperFileSize || checkFileExistence) getFolderSizes(folder) else HashMap()

        val files = when (folder) {
            FAVORITES -> favoritePaths.filter { showHidden || !it.contains("/.") }.map { File(it) }.toMutableList() as ArrayList<File>
            RECYCLE_BIN -> deletedMedia.map { File(it.path) }.toMutableList() as ArrayList<File>
            else -> File(folder).listFiles()?.toMutableList() ?: return media
        }

        for (curFile in files) {
            var file = curFile
            if (shouldStop) {
                break
            }

            var path = file.absolutePath
            var isPortrait = false
            val isImage = path.isImageFast()
            val isVideo = if (isImage) false else path.isVideoFast()
            val isGif = if (isImage || isVideo) false else path.isGif()
            val isRaw = if (isImage || isVideo || isGif) false else path.isRawFast()
            val isSvg = if (isImage || isVideo || isGif || isRaw) false else path.isSvg()

            if (!isImage && !isVideo && !isGif && !isRaw && !isSvg) {
                if (showPortraits && file.name.startsWith("img_", true) && file.isDirectory) {
                    val portraitFiles = file.listFiles() ?: continue
                    val cover = portraitFiles.firstOrNull { it.name.contains("cover", true) } ?: portraitFiles.firstOrNull()
                    if (cover != null && !files.contains(cover)) {
                        file = cover
                        path = cover.absolutePath
                        isPortrait = true
                    } else {
                        continue
                    }
                } else {
                    continue
                }
            }

            if (isVideo && (isPickImage || filterMedia and TYPE_VIDEOS == 0))
                continue

            if (isImage && (isPickVideo || filterMedia and TYPE_IMAGES == 0))
                continue

            if (isGif && filterMedia and TYPE_GIFS == 0)
                continue

            if (isRaw && filterMedia and TYPE_RAWS == 0)
                continue

            if (isSvg && filterMedia and TYPE_SVGS == 0)
                continue

            val filename = file.name
            if (!showHidden && filename.startsWith('.'))
                continue

            var size = 0L
            if (checkProperFileSize || checkFileExistence) {
                var newSize = fileSizes[path]
                if (newSize == null) {
                    newSize = file.length()
                }
                size = newSize
            }

            if ((checkProperFileSize || checkFileExistence) && size <= 0L) {
                continue
            }

            if (checkFileExistence && (!file.exists() || !file.isFile)) {
                continue
            }

            if (isRecycleBin) {
                deletedMedia.firstOrNull { it.path == path }?.apply {
                    media.add(this)
                }
            } else {
                val lastModified = lastModifieds[path] ?: file.lastModified()

                var dateTaken = lastModified
                val rawDuration = if (getVideoDurations && isVideo) context.getDuration(path) ?: 0 else 0
                val videoDuration = if (rawDuration <= 0 && isVideo && getVideoDurations) {
                    Mp4Recoverer.getVideoDuration(path) ?: 0
                } else {
                    rawDuration
                }

                if (getProperDateTaken) {
                    var newDateTaken = dateTakens[path]
                    if (newDateTaken == null) {
                        newDateTaken = if (getProperLastModified) {
                            lastModified
                        } else {
                            file.lastModified()
                        }
                    }
                    dateTaken = newDateTaken
                }

                val type = when {
                    isVideo -> TYPE_VIDEOS
                    isGif -> TYPE_GIFS
                    isRaw -> TYPE_RAWS
                    isSvg -> TYPE_SVGS
                    isPortrait -> TYPE_PORTRAITS
                    else -> TYPE_IMAGES
                }

                val isFavorite = favoriteSet.contains(path)
                val medium = Medium(null, filename, path, file.parent, lastModified, dateTaken, size, type, videoDuration, isFavorite, 0L, 0L)
                media.add(medium)
            }
        }

        return media
    }

    fun getAndroid11FolderMedia(
        isPickImage: Boolean,
        isPickVideo: Boolean,
        favoritePaths: ArrayList<String>,
        getFavoritePathsOnly: Boolean,
        getProperDateTaken: Boolean,
        dateTakens: HashMap<String, Long>
    ): HashMap<String, ArrayList<Medium>> {
        val media = HashMap<String, ArrayList<Medium>>()
        if (!isRPlus() || Environment.isExternalStorageManager()) {
            return media
        }

        val filterMedia = context.config.filterMedia
        val showHidden = context.config.shouldShowHidden
        val favoriteSet = favoritePaths.toHashSet()

        val projection = arrayOf(
            Images.Media._ID,
            Images.Media.DISPLAY_NAME,
            Images.Media.DATA,
            Images.Media.DATE_MODIFIED,
            Images.Media.DATE_TAKEN,
            Images.Media.SIZE,
            MediaStore.MediaColumns.DURATION
        )

        val uri = Files.getContentUri("external")

        context.queryCursor(uri, projection) { cursor ->
            if (shouldStop) {
                return@queryCursor
            }

            try {
                val mediaStoreId = cursor.getLongValue(Images.Media._ID)
                val filename = cursor.getStringValue(Images.Media.DISPLAY_NAME)
                val path = cursor.getStringValue(Images.Media.DATA)
                if (getFavoritePathsOnly && !favoriteSet.contains(path)) {
                    return@queryCursor
                }

                val isPortrait = false
                val isImage = path.isImageFast()
                val isVideo = if (isImage) false else path.isVideoFast()
                val isGif = if (isImage || isVideo) false else path.isGif()
                val isRaw = if (isImage || isVideo || isGif) false else path.isRawFast()
                val isSvg = if (isImage || isVideo || isGif || isRaw) false else path.isSvg()

                if (!isImage && !isVideo && !isGif && !isRaw && !isSvg) {
                    return@queryCursor
                }

                if (isVideo && (isPickImage || filterMedia and TYPE_VIDEOS == 0))
                    return@queryCursor

                if (isImage && (isPickVideo || filterMedia and TYPE_IMAGES == 0))
                    return@queryCursor

                if (isGif && filterMedia and TYPE_GIFS == 0)
                    return@queryCursor

                if (isRaw && filterMedia and TYPE_RAWS == 0)
                    return@queryCursor

                if (isSvg && filterMedia and TYPE_SVGS == 0)
                    return@queryCursor

                if (!showHidden && filename.startsWith('.'))
                    return@queryCursor

                val size = cursor.getLongValue(Images.Media.SIZE)
                if (size <= 0L) {
                    return@queryCursor
                }

                val type = when {
                    isVideo -> TYPE_VIDEOS
                    isGif -> TYPE_GIFS
                    isRaw -> TYPE_RAWS
                    isSvg -> TYPE_SVGS
                    isPortrait -> TYPE_PORTRAITS
                    else -> TYPE_IMAGES
                }

                val lastModified = cursor.getLongValue(Images.Media.DATE_MODIFIED) * 1000
                var dateTaken = cursor.getLongValue(Images.Media.DATE_TAKEN)

                if (getProperDateTaken) {
                    dateTaken = dateTakens.remove(path) ?: lastModified
                }

                if (dateTaken == 0L) {
                    dateTaken = lastModified
                }

                val videoDuration = Math.round(cursor.getIntValue(MediaStore.MediaColumns.DURATION) / 1000.toDouble()).toInt()
                val isFavorite = favoriteSet.contains(path)
                val medium =
                    Medium(null, filename, path, path.getParentPath(), lastModified, dateTaken, size, type, videoDuration, isFavorite, 0L, mediaStoreId)
                val parent = medium.parentPath.lowercase(Locale.getDefault())
                val currentFolderMedia = media[parent]
                if (currentFolderMedia == null) {
                    media[parent] = ArrayList<Medium>()
                }

                media[parent]?.add(medium)
            } catch (e: Exception) {
            }
        }

        return media
    }

    private fun getMediaOnOTG(
        folder: String, isPickImage: Boolean, isPickVideo: Boolean, filterMedia: Int, favoritePaths: ArrayList<String>,
        getVideoDurations: Boolean
    ): ArrayList<Medium> {
        val media = ArrayList<Medium>()
        val favoriteSet = favoritePaths.toHashSet()
        val files = context.getDocumentFile(folder)?.listFiles() ?: return media
        val checkFileExistence = context.config.fileLoadingPriority == PRIORITY_VALIDITY
        val showHidden = context.config.shouldShowHidden
        val OTGPath = context.config.OTGPath

        for (file in files) {
            if (shouldStop) {
                break
            }

            val filename = file.name ?: continue
            val isImage = filename.isImageFast()
            val isVideo = if (isImage) false else filename.isVideoFast()
            val isGif = if (isImage || isVideo) false else filename.isGif()
            val isRaw = if (isImage || isVideo || isGif) false else filename.isRawFast()
            val isSvg = if (isImage || isVideo || isGif || isRaw) false else filename.isSvg()

            if (!isImage && !isVideo && !isGif && !isRaw && !isSvg)
                continue

            if (isVideo && (isPickImage || filterMedia and TYPE_VIDEOS == 0))
                continue

            if (isImage && (isPickVideo || filterMedia and TYPE_IMAGES == 0))
                continue

            if (isGif && filterMedia and TYPE_GIFS == 0)
                continue

            if (isRaw && filterMedia and TYPE_RAWS == 0)
                continue

            if (isSvg && filterMedia and TYPE_SVGS == 0)
                continue

            if (!showHidden && filename.startsWith('.'))
                continue

            val size = file.length()
            if (size <= 0L || (checkFileExistence && !context.getDoesFilePathExist(file.uri.toString(), OTGPath)))
                continue

            val dateTaken = file.lastModified()
            val dateModified = file.lastModified()

            val type = when {
                isVideo -> TYPE_VIDEOS
                isGif -> TYPE_GIFS
                isRaw -> TYPE_RAWS
                isSvg -> TYPE_SVGS
                else -> TYPE_IMAGES
            }

            val path = Uri.decode(
                file.uri.toString().replaceFirst("${context.config.OTGTreeUri}/document/${context.config.OTGPartition}%3A", "${context.config.OTGPath}/")
            )
            val rawDuration = if (getVideoDurations) context.getDuration(path) ?: 0 else 0
            val videoDuration = if (rawDuration <= 0 && getVideoDurations) {
                Mp4Recoverer.getVideoDuration(path) ?: 0
            } else {
                rawDuration
            }
            val isFavorite = favoriteSet.contains(path)
            val medium = Medium(null, filename, path, folder, dateModified, dateTaken, size, type, videoDuration, isFavorite, 0L, 0L)
            media.add(medium)
        }

        return media
    }

    fun getFolderDateTakens(folder: String): HashMap<String, Long> {
        val dateTakens = HashMap<String, Long>()
        if (folder != FAVORITES) {
            val projection = arrayOf(
                Images.Media.DISPLAY_NAME,
                Images.Media.DATE_TAKEN
            )

            val uri = Files.getContentUri("external")
            val selection = "${Images.Media.DATA} LIKE ? AND ${Images.Media.DATA} NOT LIKE ?"
            val selectionArgs = arrayOf("$folder/%", "$folder/%/%")

            context.queryCursor(uri, projection, selection, selectionArgs) { cursor ->
                try {
                    val dateTaken = cursor.getLongValue(Images.Media.DATE_TAKEN)
                    if (dateTaken != 0L) {
                        val name = cursor.getStringValue(Images.Media.DISPLAY_NAME)
                        dateTakens["$folder/$name"] = dateTaken
                    }
                } catch (e: Exception) {
                }
            }
        }

        val dateTakenValues = try {
            if (folder == FAVORITES) {
                context.dateTakensDB.getAllDateTakens()
            } else {
                context.dateTakensDB.getDateTakensFromPath(folder)
            }
        } catch (e: Exception) {
            return dateTakens
        }

        dateTakenValues.forEach {
            dateTakens[it.fullPath] = it.taken
        }

        return dateTakens
    }

    fun getDateTakens(): HashMap<String, Long> {
        val dateTakens = HashMap<String, Long>()
        val projection = arrayOf(
            Images.Media.DATA,
            Images.Media.DATE_TAKEN
        )

        val uri = Files.getContentUri("external")

        try {
            context.queryCursor(uri, projection) { cursor ->
                try {
                    val dateTaken = cursor.getLongValue(Images.Media.DATE_TAKEN)
                    if (dateTaken != 0L) {
                        val path = cursor.getStringValue(Images.Media.DATA)
                        dateTakens[path] = dateTaken
                    }
                } catch (e: Exception) {
                }
            }

            val dateTakenValues = context.dateTakensDB.getAllDateTakens()

            dateTakenValues.forEach {
                dateTakens[it.fullPath] = it.taken
            }
        } catch (e: Exception) {
        }

        return dateTakens
    }

    fun getFolderLastModifieds(folder: String): HashMap<String, Long> {
        val lastModifieds = HashMap<String, Long>()
        if (folder != FAVORITES) {
            val projection = arrayOf(
                Images.Media.DISPLAY_NAME,
                Images.Media.DATE_MODIFIED
            )

            val uri = Files.getContentUri("external")
            val selection = "${Images.Media.DATA} LIKE ? AND ${Images.Media.DATA} NOT LIKE ?"
            val selectionArgs = arrayOf("$folder/%", "$folder/%/%")

            context.queryCursor(uri, projection, selection, selectionArgs) { cursor ->
                try {
                    val lastModified = cursor.getLongValue(Images.Media.DATE_MODIFIED) * 1000
                    if (lastModified != 0L) {
                        val name = cursor.getStringValue(Images.Media.DISPLAY_NAME)
                        lastModifieds["$folder/$name"] = lastModified
                    }
                } catch (e: Exception) {
                }
            }
        }

        return lastModifieds
    }

    fun getLastModifieds(): HashMap<String, Long> {
        val lastModifieds = HashMap<String, Long>()
        val projection = arrayOf(
            Images.Media.DATA,
            Images.Media.DATE_MODIFIED
        )

        val uri = Files.getContentUri("external")

        try {
            context.queryCursor(uri, projection) { cursor ->
                try {
                    val lastModified = cursor.getLongValue(Images.Media.DATE_MODIFIED) * 1000
                    if (lastModified != 0L) {
                        val path = cursor.getStringValue(Images.Media.DATA)
                        lastModifieds[path] = lastModified
                    }
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
        }

        return lastModifieds
    }

    private fun getFolderSizes(folder: String): HashMap<String, Long> {
        val sizes = HashMap<String, Long>()
        if (folder != FAVORITES) {
            val projection = arrayOf(
                Images.Media.DISPLAY_NAME,
                Images.Media.SIZE
            )

            val uri = Files.getContentUri("external")
            val selection = "${Images.Media.DATA} LIKE ? AND ${Images.Media.DATA} NOT LIKE ?"
            val selectionArgs = arrayOf("$folder/%", "$folder/%/%")

            context.queryCursor(uri, projection, selection, selectionArgs) { cursor ->
                try {
                    val size = cursor.getLongValue(Images.Media.SIZE)
                    if (size != 0L) {
                        val name = cursor.getStringValue(Images.Media.DISPLAY_NAME)
                        sizes["$folder/$name"] = size
                    }
                } catch (e: Exception) {
                }
            }
        }

        return sizes
    }

    companion object {
        private fun compareNames(o1: Medium, o2: Medium, useNumeric: Boolean): Int {
            val name1 = o1.name.normalizeString().lowercase(Locale.getDefault())
            val name2 = o2.name.normalizeString().lowercase(Locale.getDefault())
            return if (useNumeric) {
                AlphanumericComparator().compare(name1, name2)
            } else {
                name1.compareTo(name2)
            }
        }

        private fun comparePaths(o1: Medium, o2: Medium, useNumeric: Boolean): Int {
            val path1 = o1.path.lowercase(Locale.getDefault())
            val path2 = o2.path.lowercase(Locale.getDefault())
            return if (useNumeric) {
                AlphanumericComparator().compare(path1, path2)
            } else {
                path1.compareTo(path2)
            }
        }

        private fun compareDateWithTieBreaker(
            date1: Long,
            date2: Long,
            o1: Medium,
            o2: Medium,
            useNumeric: Boolean
        ): Int {
            val sec1 = date1 / 1000
            val sec2 = date2 / 1000
            return if (sec1 != sec2) {
                sec1.compareTo(sec2)
            } else {
                val nameComp = compareNames(o1, o2, useNumeric)
                if (nameComp != 0) nameComp else o1.path.compareTo(o2.path)
            }
        }

        internal fun sortMediaList(media: ArrayList<Medium>, sorting: Int) {
            if (sorting and SORT_BY_RANDOM != 0) {
                media.shuffle()
                return
            }

            val useNumeric = sorting and SORT_USE_NUMERIC_VALUE != 0
            media.sortWith { o1, o2 ->
                var result = when {
                    sorting and SORT_BY_NAME != 0 -> compareNames(o1, o2, useNumeric)
                    sorting and SORT_BY_PATH != 0 -> comparePaths(o1, o2, useNumeric)
                    sorting and SORT_BY_SIZE != 0 -> o1.size.compareTo(o2.size)
                    sorting and SORT_BY_DATE_MODIFIED != 0 -> {
                        compareDateWithTieBreaker(o1.modified, o2.modified, o1, o2, useNumeric)
                    }
                    else -> {
                        compareDateWithTieBreaker(o1.taken, o2.taken, o1, o2, useNumeric)
                    }
                }

                if (sorting and SORT_DESCENDING != 0) {
                    result *= -1
                }
                result
            }
        }
    }

    fun sortMedia(media: ArrayList<Medium>, sorting: Int) {
        sortMediaList(media, sorting)
    }

    fun groupMedia(media: ArrayList<Medium>, path: String): ArrayList<ThumbnailItem> {
        val pathToCheck = if (path.isEmpty()) SHOW_ALL else path
        val currentGrouping = context.config.getFolderGrouping(pathToCheck)
        if (currentGrouping and GROUP_BY_NONE != 0) {
            return media as ArrayList<ThumbnailItem>
        }

        val thumbnailItems = ArrayList<ThumbnailItem>()
        if (context.config.scrollHorizontally) {
            media.mapTo(thumbnailItems) { it }
            return thumbnailItems
        }

        val mediumGroups = LinkedHashMap<String, ArrayList<Medium>>()
        media.forEach {
            val key = it.getGroupingKey(currentGrouping)
            if (!mediumGroups.containsKey(key)) {
                mediumGroups[key] = ArrayList()
            }
            mediumGroups[key]!!.add(it)
        }

        val sortDescending = currentGrouping and GROUP_DESCENDING != 0
        val sorted = if (currentGrouping and GROUP_BY_LAST_MODIFIED_DAILY != 0 || currentGrouping and GROUP_BY_LAST_MODIFIED_MONTHLY != 0 ||
            currentGrouping and GROUP_BY_DATE_TAKEN_DAILY != 0 || currentGrouping and GROUP_BY_DATE_TAKEN_MONTHLY != 0
        ) {
            mediumGroups.toSortedMap(if (sortDescending) compareByDescending {
                it.toLongOrNull() ?: 0L
            } else {
                compareBy { it.toLongOrNull() ?: 0L }
            })
        } else {
            mediumGroups.toSortedMap(if (sortDescending) compareByDescending { it } else compareBy { it })
        }

        mediumGroups.clear()
        for ((key, value) in sorted) {
            mediumGroups[key] = value
        }

        val today = formatDate(System.currentTimeMillis().toString(), true)
        val yesterday = formatDate((System.currentTimeMillis() - DAY_SECONDS * 1000).toString(), true)
        for ((key, value) in mediumGroups) {
            var currentGridPosition = 0
            val sectionKey = getFormattedKey(key, currentGrouping, today, yesterday, value.size)
            thumbnailItems.add(ThumbnailSection(sectionKey))

            value.forEach {
                it.gridPosition = currentGridPosition++
            }

            thumbnailItems.addAll(value)
        }

        return thumbnailItems
    }

    private fun getFormattedKey(key: String, grouping: Int, today: String, yesterday: String, count: Int): String {
        var result = when {
            grouping and GROUP_BY_LAST_MODIFIED_DAILY != 0 || grouping and GROUP_BY_DATE_TAKEN_DAILY != 0 -> getFinalDate(
                formatDate(key, true),
                today,
                yesterday
            )

            grouping and GROUP_BY_LAST_MODIFIED_MONTHLY != 0 || grouping and GROUP_BY_DATE_TAKEN_MONTHLY != 0 -> formatDate(key, false)
            grouping and GROUP_BY_FILE_TYPE != 0 -> getFileTypeString(key)
            grouping and GROUP_BY_EXTENSION != 0 -> key.uppercase(Locale.getDefault())
            grouping and GROUP_BY_FOLDER != 0 -> context.humanizePath(key)
            else -> key
        }

        if (result.isEmpty()) {
            result = context.getString(org.fossify.commons.R.string.unknown)
        }

        return if (grouping and GROUP_SHOW_FILE_COUNT != 0) {
            "$result ($count)"
        } else {
            result
        }
    }

    private fun getFinalDate(date: String, today: String, yesterday: String): String {
        return when (date) {
            today -> context.getString(org.fossify.commons.R.string.today)
            yesterday -> context.getString(org.fossify.commons.R.string.yesterday)
            else -> date
        }
    }

    private fun formatDate(timestamp: String, showDay: Boolean): String {
        return if (timestamp.areDigitsOnly()) {
            val cal = Calendar.getInstance(Locale.ENGLISH)
            cal.timeInMillis = timestamp.toLong()
            val format = if (showDay) context.config.dateFormat else "MMMM yyyy"
            DateFormat.format(format, cal).toString()
        } else {
            ""
        }
    }

    private fun getFileTypeString(key: String): String {
        val stringId = when (key.toInt()) {
            TYPE_IMAGES -> R.string.images
            TYPE_VIDEOS -> R.string.videos
            TYPE_GIFS -> R.string.gifs
            TYPE_RAWS -> R.string.raw_images
            TYPE_SVGS -> R.string.svgs
            else -> R.string.portraits
        }
        return context.getString(stringId)
    }
    private fun isValidDiskDir(dir: File?): Boolean {
        return dir != null && dir.exists() && dir.isDirectory && !dir.name.startsWith(".")
    }

    private fun collectDiskFolders(root: File?, maxDepth: Int, target: MutableSet<String>) {
        if (!isValidDiskDir(root)) return
        val children = root?.listFiles() ?: return
        for (child in children) {
            if (!child.isDirectory || child.name.startsWith(".")) continue
            target.add(child.absolutePath)
            traverseSubFolders(child, maxDepth, target)
        }
    }

    private fun traverseSubFolders(child: File, maxDepth: Int, target: MutableSet<String>) {
        if (maxDepth <= 1) return
        val subChildren = child.listFiles()
        if (subChildren != null && subChildren.size <= MAX_SUBDIRS_TO_TRAVERSE) {
            collectDiskFolders(child, maxDepth - 1, target)
        }
    }

    private fun getMediaTypeForPath(path: String, filterMedia: Int): Int? {
        val type = when {
            path.isImageFast() -> TYPE_IMAGES
            path.isVideoFast() -> TYPE_VIDEOS
            path.isGif() -> TYPE_GIFS
            path.isRawFast() -> TYPE_RAWS
            path.isSvg() -> TYPE_SVGS
            else -> return null
        }
        return if (filterMedia and type != 0) type else null
    }

    fun parseMediaCursorRow(
        cursor: Cursor,
        favoriteSet: Set<String>,
        filterMedia: Int,
        showHidden: Boolean
    ): Medium? {
        val path = cursor.getStringValue(Images.Media.DATA) ?: return null
        val filename = cursor.getStringValue(Images.Media.DISPLAY_NAME) ?: return null
        if (!showHidden && filename.startsWith('.')) return null

        val size = cursor.getLongValue(Images.Media.SIZE)
        if (size <= 0L) return null

        val type = getMediaTypeForPath(path, filterMedia) ?: return null
        return buildMediumFromCursor(cursor, path, filename, size, type, favoriteSet)
    }

    private fun buildMediumFromCursor(
        cursor: Cursor,
        path: String,
        filename: String,
        size: Long,
        type: Int,
        favoriteSet: Set<String>
    ): Medium {
        val mediaStoreId = cursor.getLongValue(Images.Media._ID)
        val lastModified = cursor.getLongValue(Images.Media.DATE_MODIFIED) * 1000
        val dateTakenRaw = cursor.getLongValue(Images.Media.DATE_TAKEN)
        val dateTaken = if (dateTakenRaw != 0L) dateTakenRaw else lastModified

        val durationIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
        val rawDuration = if (durationIndex != -1) cursor.getInt(durationIndex) else 0
        val videoDuration = Math.round(rawDuration / 1000.toDouble()).toInt()
        val isFavorite = favoriteSet.contains(path)
        return Medium(
            null, filename, path, path.getParentPath(),
            lastModified, dateTaken, size, type, videoDuration, isFavorite, 0L, mediaStoreId
        )
    }

    fun fetchNewMediaStoreMedia(sinceId: Long, sinceDateModifiedSec: Long): ArrayList<Medium> {
        val newMedia = ArrayList<Medium>()
        val filterMedia = context.config.filterMedia
        if (filterMedia == 0) return newMedia

        val uri = Files.getContentUri("external")
        val projection = arrayOf(
            Images.Media._ID,
            Images.Media.DISPLAY_NAME,
            Images.Media.DATA,
            Images.Media.DATE_MODIFIED,
            Images.Media.DATE_TAKEN,
            Images.Media.SIZE,
            MediaStore.MediaColumns.DURATION
        )

        val idClause = if (sinceId > 0L) "${Images.Media._ID} > $sinceId" else null
        val dateClause = if (sinceDateModifiedSec > 0L) {
            "${Images.Media.DATE_MODIFIED} > $sinceDateModifiedSec"
        } else {
            null
        }
        val deltaClause = when {
            idClause != null && dateClause != null -> "($idClause OR $dateClause)"
            idClause != null -> idClause
            dateClause != null -> dateClause
            else -> null
        }

        val typeClause = "(media_type = 1 OR media_type = 3)"
        val selection = if (deltaClause != null) "$deltaClause AND $typeClause" else typeClause
        val showHidden = context.config.shouldShowHidden
        val favoriteSet = context.getFavoritePaths().toHashSet()

        try {
            context.queryCursor(uri, projection, selection) { cursor ->
                parseMediaCursorRow(cursor, favoriteSet, filterMedia, showHidden)?.let {
                    newMedia.add(it)
                }
            }
        } catch (ignored: Exception) {
        }

        return newMedia
    }

    fun syncActiveFilesystemFolders(): ArrayList<Medium> {
        val updatedMedia = ArrayList<Medium>()
        try {
            val activeFolders = collectActiveFolders()
            val knownDirs = context.directoryDB.getAll().associateBy { it.path }
            val favoritePaths = context.getFavoritePaths()
            val filterMedia = context.config.filterMedia
            if (filterMedia == 0) return updatedMedia

            for (folderPath in activeFolders) {
                if (shouldStop) break
                scanFolderIfChanged(folderPath, knownDirs[folderPath], favoritePaths, updatedMedia)
            }
        } catch (ignored: Exception) {
        }
        return updatedMedia
    }

    private fun collectActiveFolders(): LinkedHashSet<String> {
        val activeFolders = LinkedHashSet<String>()
        activeFolders.addAll(context.config.includedFolders)
        val rootPaths = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        )
        for (root in rootPaths) {
            collectDiskFolders(root, MAX_FOLDER_DEPTH, activeFolders)
        }
        return activeFolders
    }

    private fun scanFolderIfChanged(
        folderPath: String,
        known: Directory?,
        favoritePaths: ArrayList<String>,
        updatedMedia: ArrayList<Medium>
    ) {
        val dirFile = File(folderPath)
        if (!dirFile.exists() || !dirFile.isDirectory) return

        val diskModified = dirFile.lastModified()
        val maxFileModified = context.getFolderMaxFileModified(folderPath)
        if (known != null && diskModified <= known.modified && maxFileModified <= known.modified) return

        val files = getFilesFrom(
            curPath = folderPath,
            isPickImage = false,
            isPickVideo = false,
            getProperDateTaken = false,
            getProperLastModified = false,
            getProperFileSize = false,
            favoritePaths = favoritePaths,
            getVideoDurations = false,
            lastModifieds = HashMap(),
            dateTakens = HashMap(),
            android11Files = null
        )
        if (files.isNotEmpty()) {
            updatedMedia.addAll(files)
            recordScannedDirectory(folderPath, known, diskModified, files)
        }
    }

    private fun recordScannedDirectory(
        folderPath: String,
        known: Directory?,
        diskModified: Long,
        files: List<Medium>
    ) {
        val maxFileModified = files.maxOfOrNull { it.modified } ?: 0L
        val maxModified = maxOf(diskModified, maxFileModified)
        val isInternal = folderPath.startsWith(context.config.internalStoragePath)
        val dir = Directory(
            id = known?.id,
            path = folderPath,
            tmb = files.first().path,
            name = folderPath.getFilenameFromPath(),
            mediaCnt = files.size,
            modified = maxModified,
            taken = files.first().taken,
            size = files.sumOf { it.size },
            location = if (isInternal) LOCATION_INTERNAL else LOCATION_SD,
            types = files.first().type,
            sortValue = ""
        )
        context.directoryDB.insert(dir)
    }
}
