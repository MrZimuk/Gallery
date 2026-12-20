---
name: media-notes-metadata
description: >-
  Guides edits to embedded UTF-8 media notes, binary metadata readers/writers
  (JPEG, PNG, WebP, JXL, MP4/M4V/MOV/3GP, MKV/WebM), folder ignore matching,
  and single/bulk note editing UI in this Gallery fork. Use when modifying
  MediaNoteHelper, ImageExifPatcher, ExifUtils, JxlMetadataHelper,
  Mp4MetadataHelper, MkvMetadataHelper, IsoBoxUtils, MediaNoteBottomSheetDialog,
  note toolbar/CAB actions, or note unit tests.
---

# Media Notes & Binary Metadata

## Source-of-Truth Files
- **Entry point & cache**: `app/src/main/kotlin/org/fossify/gallery/helpers/MediaNoteHelper.kt`
- **Format handlers**:
  - `helpers/ImageExifPatcher.kt` + `extensions/ExifUtils.kt` (JPEG, PNG, WebP EXIF `UserComment`)
  - `helpers/JxlMetadataHelper.kt` (JPEG XL ISO/IEC 18181-2 `Exif` / `brob`-compressed `Exif` boxes)
  - `helpers/Mp4MetadataHelper.kt` (ISOBMFF `moov/udta/meta/ilst/©cmt`)
  - `helpers/MkvMetadataHelper.kt` (Matroska/WebM `Segment/Tags/Tag/SimpleTag` `COMMENT`)
  - `helpers/IsoBoxUtils.kt` (shared `SeekableBoxChannel`, `FileChannelBoxChannel`, `IsoBoxHeader`, 32/64-bit box header helpers)
- **Folder ignore matching**: `Config.isFolderMatch` / `isFolderNoteIgnored` / `isPathNoteIgnored` (`helpers/Config.kt`)
- **UI & editing flows**: `extensions/Activity.kt` (`editMediaNote`, `editBulkMediaNotes`), `dialogs/MediaNoteBottomSheetDialog.kt` (`BulkMode.REPLACE`, `APPEND`, `CLEAR`), `adapters/DirectoryAdapter.kt` (`cab_ignore_notes`, `cab_allow_notes`), `adapters/MediaAdapter.kt` (`cab_edit_note`, async thumbnail badges)
- **Unit tests**: `app/src/test/kotlin/org/fossify/gallery/helpers/` (`ImageExifPatcherTest.kt`, `JxlMetadataHelperTest.kt`, `Mp4MetadataHelperTest.kt`, `MkvMetadataHelperTest.kt`, `NoteFolderIgnoreTest.kt`)

## Core Architecture & Format Invariants

1. **Supported formats & caching (`MediaNoteHelper`)**
   - Check supported extensions and MIME types directly in `MediaNoteHelper.kt`.
   - Notes are file-only (no sidecar files or persistent disk note cache). Maintain only the transient in-memory `noteCache` (`LruCache` keyed by `"$pathOrUri|$modified|$size"`) and bounded `noteCheckExecutor` for async thumbnail badge lookups (`getCachedHasNote` / `checkHasNoteAsync`).
   - Support both local `File` paths and `content://` URIs (`FdBoxChannel` using `Os.pread` / `Os.pwrite` / `Os.ftruncate` / `Os.fsync`, plus `needsStupidWritePermissions` / `getDocumentFile` fallback for SD/OTG).

2. **Format-specific safety rules**
   - **JPEG / PNG / WebP**: Do **not** replace `ImageExifPatcher` with `ExifInterface.getAttribute`/`setAttribute`—`getAttribute` turns bytes `< 32` (including `\n`) into `?` and `setAttribute` writes `US-ASCII` (corrupting Unicode). Bootstrap a WebP EXIF chunk via `ExifInterface` when missing (`needsWebpExifBootstrap`) and preserve multiline and Unicode `UserComment`.
   - **JPEG XL**: Decompress `brob`-wrapped `Exif` boxes (via `org.brotli:dec`), losslessly wrap bare `FF 0A` codestreams into a container, and preserve existing camera TIFF tags across both byte orders (adding an Exif IFD when absent).
   - **ISOBMFF (MP4/M4V/MOV/3GP)**: Never re-encode or copy `mdat`. Reuse adjacent `free` boxes or relocate `moov` to EOF leaving a `free` box. **Always reject fragmented MP4s** (`moof`/`mvex`/`mfra`/`sidx`) without mutating bytes. Preserve description fallback (`©des`) read/clear behavior.
   - **Matroska / WebM**: Never copy `Cluster` streams. Support `matroska` and `webm` doctypes and unknown-size `Segment`. Locate post-`Cluster` `Tags` via `SeekHead` (`Seek(Tags)` / `Seek(Cues)`) with sequential `Cluster`-header fallback (`MAX_CLUSTER_FALLBACK_HOPS`). Reuse pre-cluster `Void` space (including edge-case gap widening) or relocate `Tags` to EOF while updating `SeekHead` and voiding old tags; **zero out voided `Tags` payloads** rather than leaving cleared note text behind. Preserve track/other tags and description fallback.

3. **Write & state-sync invariants**
   - Always gate reads/writes through `MediaNoteHelper.isSupported(...)`, which enforces `noteIgnoredFolders` (exists to exclude OEM camera `UserComment` telemetry cleanly without heuristic parsing) via `Config.isFolderMatch`: exact or subfolder match only—never sibling prefix, never empty/root path, checked by each file's actual directory path across all views (including All Media, Favorites, and Search).
   - Never mutate bytes on malformed, unsupported, or fragmented inputs.
   - Preserve `lastModified` on disk and in MediaStore (`targetFile.setLastModified` + `context.updateLastModified`).
   - Whenever a write changes file size, keep **all four layers** in sync:
     1. Room DB (`mediaDB.updateSize`)
     2. In-memory list (`MediaActivity.mMedia`)
     3. `ShowAllCache.updateSize`
     4. `MediaNoteHelper.noteCache` (evict old `path|mod|oldSize`, insert `path|mod|newSize`)

4. **UI surfaces to keep in sync**
   - Viewer bottom action flag: `BOTTOM_ACTION_EDIT_NOTE` in `Constants.kt` (icon toggles between filled/empty/off drawables).
   - When changing note behavior, icons, or visibility, check **all** viewer surfaces: `ViewPagerActivity`, `PhotoVideoActivity`, `PhotoFragment`, `VideoFragment`, and `VideoPlayerActivity`.
   - Keep file I/O and metadata rewriting off the main thread.

## Verification
- Add or extend pure-JVM JUnit 4 tests in `app/src/test/kotlin/org/fossify/gallery/helpers/` using synthetic byte fixtures whenever changing binary parsers or `Config.isFolderMatch`. Cover round-trip read/write/clear, Unicode/multiline text, preserved metadata/streams, space reuse vs relocation, and malformed/unsupported rejection.
- Run:
  - `.\gradlew.bat :app:testFossDebugUnitTest`
  - `.\gradlew.bat :app:detekt`
  - `.\gradlew.bat :app:lintFossDebug` (if touching resources, threading, permissions, or manifest)
  - `.\gradlew.bat :app:assembleFossDebug` (if touching UI/wiring)
- Note any manual device checks not covered by JVM tests (e.g., SD/OTG SAF `content://` writes, MediaStore timestamp preservation, large real-world media files).

## Maintenance
- If you add a new format handler, change a write/sync invariant, or rename an entry point, update this skill in the same task.
