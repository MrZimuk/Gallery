---
name: scanning-cache-db
description: >-
  Guides edits to fast directory scanning, ShowAllCache delta sync, dead-file
  auto-pruning, external date-change detection, MediaStore/filesystem path
  normalization, sorting tie-breakers, grouping caches, Room GalleryDatabase /
  MediumDao queries, folder-view default navigation, adapter selection keys,
  and recycle bin timestamp preservation. Use when modifying ShowAllCache,
  MediaFetcher, MainActivity/MediaActivity scanning or back navigation,
  Context.kt/String.kt scan helpers, GalleryDatabase, MediumDao, Medium,
  DirectoryAdapter, MediaAdapter, or recycle bin helpers.
---

# Scanning, Caching, Sorting, Database & Navigation

## Source-of-Truth Files
- **Cache & delta sync**: `app/src/main/kotlin/org/fossify/gallery/helpers/ShowAllCache.kt`, `app/src/main/kotlin/org/fossify/gallery/App.kt`
- **Scanning & sync**: `helpers/MediaFetcher.kt`, `extensions/Context.kt`, `extensions/String.kt`, `activities/MainActivity.kt`, `activities/MediaActivity.kt`, `asynctasks/GetMediaAsynctask.kt`
- **DB & models**: `databases/GalleryDatabase.kt`, `interfaces/MediumDao.kt`, `models/Medium.kt`
- **Adapters & recycle bin**: `adapters/DirectoryAdapter.kt`, `adapters/MediaAdapter.kt`, `extensions/Activity.kt` (`movePathsInRecycleBin`)

## Core Invariants

1. **`ShowAllCache` coherence**
   - Cache is keyed by `(filterMedia, sorting, grouping)` plus delta fingerprints (`latestMediaId`, `latestMediaDateId`, `mediaCount`, `latestFsHash`, `latestGeneration`).
   - **Never share the same `ArrayList` reference** between `ShowAllCache` and `MediaActivity.mMedia`—`onDestroy()`'s `mMedia.clear()` silently empties the cache and triggers a slow full `GetMediaAsynctask` disk crawl with duplicate spinners. Always keep defensive copies (`ArrayList(items)`).
   - Always call `ShowAllCache.removeMedia`, `updateFavorite`, `updateSize`, or `clear` on media mutations, and preserve `ShowAllCache.clear()` in `App.onTrimMemory(level >= TRIM_MEMORY_MODERATE)`.
   - Use `ShowAllCache.checkDelta(...)` (which runs `syncDeltaMedia()`, MediaStore generation, root filesystem hash, and DB count) rather than bypassing delta checks.

2. **Fast scanning & path normalization**
   - Do not reintroduce full recursive disk crawls on hot launch/resume paths, and never call `getFoldersToScan()` before cache checks.
   - Keep **both** MediaStore delta ingestion (`fetchNewMediaStoreMedia`) and nested filesystem discovery (beyond depth 1) active alongside dead-file auto-pruning—files synced directly on disk (e.g., Syncthing) may have no MediaStore broadcasts.
   - Keep external-change hooks intact: `MainActivity.onResume()` must restart `checkLastMediaChanged()`, `reconcileCachedDirectory` must check dates (`isFolderDateChanged`) as well as counts, and `MediaActivity.onResume()` must not blindly skip refreshes when returning from external apps (distinct from internal viewer return).
   - Avoid `O(N²)` `ArrayList.contains()` lookups on path lists (use `HashSet` / `HashMap`).
   - Keep `String.getDistinctPath()` fast-pathing `/sdcard` and `/storage/` without calling expensive `File.canonicalPath` on every item.
   - Keep `.nomedia` visibility results cached in `folderNoMediaStatuses` (`String.shouldFolderBeVisible`).
   - Avoid scattering new noisy logs in hot paths (`GALLERY_BENCH` `Log.e` markers already exist in scanning/cache code—leave existing ones untouched unless asked).

3. **Sorting & grouping**
   - `MediaFetcher.sortMedia` compares `SORT_BY_DATE_MODIFIED` and date-taken timestamps truncated to whole seconds (`date / 1000`), breaking ties by filename (honoring `SORT_USE_NUMERIC_VALUE` with `AlphanumericComparator`) and then `path`, flipping consistently with `SORT_DESCENDING`.
   - `Medium.getDayStartTS(...)` caches daily/monthly bucket boundaries in `@Volatile` fields with `@Synchronized`.

4. **Room database & migrations**
   - Always check `GalleryDatabase.kt` for the current schema version and existing `Migration` chain.
   - Any schema change requires bumping the DB version and adding an explicit `Migration` (do not rely on destructive fallback).
   - Keep custom `MediumDao` helpers aligned with callers (`getAllMedia`, `getMediaCount`, `getMaxLastModified`, `deleteMediaList`, `getMedium`, `updateDeletedWithLastModified`, `updateSize`).

5. **Navigation, adapter keys & recycle bin**
   - **Folder view default**: `MainActivity` resets `config.showAll = false` when `savedInstanceState == null`. `MediaActivity` resets `config.showAll = false` when backing out of `mShowAll` and checks `isTaskRoot` before launching `MainActivity` (otherwise `finish()`). `ViewPagerActivity.refreshViewPager` skips reloading when `mShowAll && mMediaFiles.isNotEmpty()`.
   - **Viewer list cleanup**: Keep `mMediaFiles.clear()` and `mSlideshowMedia.clear()` in `ViewPagerActivity.onDestroy()` so large-library references don't trigger OOMs after browsing fullscreen items.
   - **Unique adapter selection keys**: In `DirectoryAdapter` and `MediaAdapter`, **never** revert to `path.hashCode()` (collisions corrupt selection counts and multi-select actions). Keep the monotonic integer maps (`pathToKeyMap`, `keyToDirMap` / `keyToMediumMap`, `nextKey`, `rebuildKeyMaps()`), which also keep bulk selection lookups `O(1)` instead of `O(N²)`.
   - **Recycle bin**: Preserve `last_modified` across recycle bin moves (`movePathsInRecycleBin` and `MediumDao.updateDeletedWithLastModified`).

## Verification
- Run:
  - `.\gradlew.bat :app:testFossDebugUnitTest`
  - `.\gradlew.bat :app:detekt`
  - `.\gradlew.bat :app:lintFossDebug` (if touching threading, Room, or permissions)
  - `.\gradlew.bat :app:assembleFossDebug`
- Manually list device checks not covered by JVM builds: fresh launch vs return from viewer, `SHOW_ALL` delta sync after external file additions/deletions/date edits, multi-select counts, and recycle bin move/restore timestamps.

## Maintenance
- If you change caching fingerprints, scan triggers, sorting tie-breakers, DB migration conventions, or navigation invariants, update this skill in the same task.
