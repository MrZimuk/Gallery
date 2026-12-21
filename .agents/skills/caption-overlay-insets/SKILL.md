---
name: caption-overlay-insets
description: >-
  Guides edits to the media note caption overlay, scrolling/swipe touch
  disambiguation, video hold gesture passthrough, notch/camera cutout insets,
  portrait/landscape caption positioning, and caption appearance settings. Use
  when modifying MediaCaptionView, CaptionScrollView, MediaCaptionPositionHelper,
  BaseViewerActivity, NoteCaptionHeightDialog, note caption settings, or
  caption layouts/insets in viewer activities and fragments.
---

# Caption Overlay, Positioning, Insets & Hold Gesture

## Source-of-Truth Files
- **Views & layout**: `app/src/main/kotlin/org/fossify/gallery/views/MediaCaptionView.kt` (includes `CaptionScrollView`), `app/src/main/res/layout/layout_media_caption.xml`
- **Positioning & inset math**: `app/src/main/kotlin/org/fossify/gallery/helpers/MediaCaptionPositionHelper.kt`, `app/src/main/kotlin/org/fossify/gallery/activities/BaseViewerActivity.kt`
- **Settings**: `helpers/Constants.kt` (keys, min/max/default values), `helpers/Config.kt` (clamped getters/setters), `dialogs/NoteCaptionHeightDialog.kt`, `activities/SettingsActivity.kt` (`setupNotePercentSetting`), `res/layout/activity_settings.xml`, `res/values/strings.xml`
- **Viewer surfaces**: `PhotoFragment`, `VideoFragment`, `VideoPlayerActivity`, `ViewPagerActivity`, `PhotoVideoActivity`

## Core Invariants

1. **States & preferences**
   - `MediaCaptionView.DisplayState` has three states: `HIDDEN`, `EXPANDED`, `COLLAPSED`.
   - Read current keys, enum values, ranges, and defaults directly from `Constants.kt` and `Config.kt` (vertical/horizontal height percents fall back to legacy `NOTE_CAPTION_HEIGHT_PERCENT`; portrait modes distinguish bottom bar, bottom bar shifting vertical/square media to top, top bar, and top bar shifting media to bottom—falling back to legacy `NOTE_ALIGN_VERTICAL_MEDIA_TOP`; landscape modes distinguish side panel, bottom bar, and side panel shifting media).
   - For any new note percentage setting, follow the existing pattern across `Constants.kt`, `Config.kt`, `activity_settings.xml`, `values/strings.xml`, and `SettingsActivity.kt` reusing `setupNotePercentSetting` and `NoteCaptionHeightDialog`.

2. **Swipe vs scroll touch disambiguation (`CaptionScrollView`)**
   - Horizontal swipes (`dx > touchSlop && dx > dy`) must return `false` so `ViewPager` page swiping stays smooth.
   - Vertical scrolling steals interception only when the content can scroll vertically and `dy > touchSlop && dy >= dx`.

3. **Video hold gesture passthrough (`MediaCaptionView.dispatchTouchEvent`)**
   - When `onHoldTouchEvent` returns `true` in `EXPANDED` state, dispatch a single `ACTION_CANCEL` to children and consume events until `ACTION_UP` / `ACTION_CANCEL`.
   - Used by both `VideoFragment` and `VideoPlayerActivity`—keep them aligned when changing gesture handling.

4. **Notch / camera cutout & inset alignment**
   - `BaseViewerActivity` sets `padCutout = false` and owns `ensureDisplayCutoutMode()`, `setupEdgeToEdge(...)`, and `applyProperHorizontalInsets(view, useNoteCutoutPreference)`.
   - On some Android 16 / OEM builds (observed on Vivo), the system mirrors `displayCutout` into `navigationBars` even when `navigationBars()` is hidden—never replace `MediaCaptionPositionHelper.computeCutoutFreeNavInsets` with raw `Type.navigationBars()` or `Type.systemBars()` when `noteIgnoreCameraCutout` is enabled.
   - Keep `BaseViewerActivity`, `MediaCaptionPositionHelper.computeCutoutFreeNavInsets`, and `MediaCaptionView` aligned whenever changing notch, cutout, fullscreen, or top-alignment behavior.

5. **Prevent jumping on open**
   - Portrait vertical media shift (up to top or down to bottom) and landscape side shift apply only when `state == EXPANDED` and the media is zoomed out (`zoom <= MediaCaptionPositionHelper.ZOOM_TOLERANCE`).
   - In `PhotoFragment.addZoomableView()`, copy **both** `translationX` and `translationY` from `binding.gesturesView` to `binding.subsamplingView`, gate `subsamplingView` alignment on `sWidth > 0 && sHeight > 0`, and use `animate = false` for initial programmatic loads so media never flashes to center before snapping back.
   - Always call `updateLayoutBounds` before positioning so orientation, fullscreen state, and safe top clearance are current.

## Verification
- Run:
  - `.\gradlew.bat :app:detekt`
  - `.\gradlew.bat :app:lintFossDebug` (layouts/resources/touch accessibility—note `ClickableViewAccessibility` is fatal)
  - `.\gradlew.bat :app:assembleFossDebug`
- Manually list device checks not covered by JVM builds: portrait/landscape transitions, notch/cutout phones (with `showNotch` and `noteIgnoreCameraCutout` toggled), top-aligned portrait and landscape boxes (including portrait bottom-media shift in fullscreen and with bottom bar/seekbar visible), initial open with no position jump, `ViewPager` horizontal swipe over long notes, and hold gesture on expanded captions during video playback.

## Maintenance
- If you add a caption setting, state, or inset rule, update this skill in the same task (without duplicating exact constant values that live in `Constants.kt`).
