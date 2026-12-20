---
name: mjpeg-mpng-playback
description: >-
  Guides edits to MJPEG and MPNG video playback, Matroska/WebM frame
  extraction, multi-threaded BitmapFactory decoding and bitmap pooling, Glide
  thumbnail decoders, and malformed/non-standard MP4 recovery. Use when
  modifying MjpegMatroskaExtractor, anything under mjpeg/, SvgModule,
  Mp4Recoverer, PropertiesDialog, or ExoPlayer setup in VideoFragment or
  VideoPlayerActivity.
---

# MJPEG / MPNG Playback, Thumbnails & Malformed MP4 Recovery

## Source-of-Truth Files
- **Extractor (Java, Media3 package)**: `app/src/main/java/androidx/media3/extractor/mkv/MjpegMatroskaExtractor.java`
- **Playback pipeline**: `app/src/main/kotlin/org/fossify/gallery/mjpeg/`
  - `MjpegExtractorsFactory.kt`, `MjpegRenderersFactory.kt`
  - `BitmapFactoryVideoRenderer.kt`, `BitmapFactoryDecoder.kt`, `BitmapDecoderOutputBuffer.kt`
- **Thumbnails & resolution**: `mjpeg/MjpegGlideDecoders.kt`, `mjpeg/MjpegThumbnailExtractor.kt`, `svg/SvgModule.kt`
- **Malformed MP4 recovery**: `helpers/Mp4Recoverer.kt`, `dialogs/PropertiesDialog.kt`
- **Player & viewer callers**: `fragments/VideoFragment.kt`, `activities/VideoPlayerActivity.kt`, `activities/ViewPagerActivity.kt`, `helpers/MediaFetcher.kt`

## Core Invariants

1. **Keep both ExoPlayer players in sync**
   - Any extractor, renderer, or `MediaSource` change must be applied identically in **both** `VideoFragment.kt` and `VideoPlayerActivity.kt`.

2. **Media3 opt-in & package placement**
   - `MjpegMatroskaExtractor.java` intentionally lives in `androidx.media3.extractor.mkv` to reuse Media3 extractor internals.
   - Annotate unstable Media3 callers with `@OptIn(UnstableApi::class)` (Kotlin) or `@UnstableApi` (Java); `UnsafeOptInUsageError` is a fatal lint error.

3. **Extractor & cues caching**
   - `MjpegExtractorsFactory` prepends `MjpegMatroskaExtractor` ahead of `DefaultExtractorsFactory`.
   - It handles `V_MJPEG`, `V_PNG`, `V_PNG/ISO/RGBA`, and FourCC `MPNG`/`mpng`, with a static `CUES_CACHE` (`LruCache`) to avoid repeated cues parsing on loop/seek. Keep both codec paths and cache semantics intact.

4. **Multi-threaded decoder & bitmap pool safety (`BitmapFactoryDecoder` / `BitmapFactoryVideoRenderer`)**
   - `MjpegRenderersFactory` prepends `BitmapFactoryVideoRenderer` ahead of MediaCodec renderers.
   - `BitmapFactoryDecoder` decodes on bounded daemon workers with `ReentrantLock`, generation-based `flush()` discard, and mutable `ARGB_8888` `inBitmap` pooling; `BitmapDecoderOutputBuffer.release()` returns bitmaps to the pool.
   - **Always preserve**:
     - `BitmapFactoryVideoRenderer.canReuseDecoder()` returning `REUSE_RESULT_YES_WITHOUT_RECONFIGURATION` for supported MJPEG/MPNG MIME types (default `REUSE_RESULT_NO` tears down the decoder and drops the `inBitmap` pool on every `REPEAT_MODE_ONE` loop seam, causing severe loop lag).
     - Bitmap recycling on **every** exit path (drop, skip, flush, and release—not just `renderOutputBufferToSurface`) so dropped frames cannot drain the pool into a fresh-allocation spiral.
     - Bounded multi-threaded decoding (single-thread decode falls behind on high-fps MPNG/MJPEG streams).
     - The `inBitmap` retry fallback on **both** `null` return and `IllegalArgumentException` (some Android versions return `null` instead of throwing).
     - The `job.discarded || job.generation != generation` check in `finishJob` (prevents stale frames after seek/flush).
     - Only recycling an unused candidate bitmap when reuse wasn't rejected for incompatible size/config (`!decoded.fallback`).
     - `hasRenderedFirstFrame = false` cleanup in `onDisabled()` and `onReset()`, and clearing `decoder` in `releaseDecoder()`.

5. **Glide thumbnails & malformed MP4 recovery**
   - `SvgModule` prepends `MjpegAssetFileDescriptorDecoder`, `MjpegParcelFileDescriptorDecoder`, `MjpegInputStreamDecoder`, and `MjpegByteBufferDecoder` before built-in decoders.
   - `MjpegGlideDecoders` delegates PFD/AFD sources to `Mp4Recoverer` when `isMalformedMp4(...)` matches.
   - **Preserve original file descriptor position** when probing `ParcelFileDescriptor` or `AssetFileDescriptor`.
   - `PropertiesDialog` wraps `org.fossify.commons.dialogs.PropertiesDialog` for malformed MP4s and falls back to `Mp4Recoverer` and `MjpegThumbnailExtractor` for duration/resolution.

## Verification
- Run:
  - `.\gradlew.bat :app:detekt`
  - `.\gradlew.bat :app:lintFossDebug` (critical for `@OptIn(UnstableApi::class)` and `Recycle`)
  - `.\gradlew.bat :app:assembleFossDebug`
- Manually list device checks not covered by JVM builds: MJPEG/MPNG loop smoothness without stutter or OOM, seeking/flushing, rotation/surface recreation, thumbnail generation, and malformed MP4 playback + properties metadata.

## Maintenance
- If you add a codec/container path, adjust pooling/threading rules, or wire another player/recovery caller, update this skill in the same task.
