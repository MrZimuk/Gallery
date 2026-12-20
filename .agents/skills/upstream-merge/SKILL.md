---
name: upstream-merge
description: >-
  Runbook for merging upstream FossifyOrg/Gallery release tags into the custom
  branch without losing custom fork features or introducing avoidable conflicts.
  Use when asked to update custom to a new upstream release tag or merge
  upstream/main.
---

# Merging Upstream Release Tags into `custom`

## Prerequisites
- Ensure `git status` is clean on `custom` before starting.
- Fetch tags from the `upstream` remote (`git fetch upstream --tags`).

## Merge Steps
1. Merge the requested release tag into `custom` (e.g., `git merge <tag>`).
2. Watch high-conflict custom hotspots and preserve custom behavior on both sides:
   - `gradle.properties`: keep the Gradle cache/parallel/config-cache flags while taking upstream `VERSION_NAME` / `VERSION_CODE` updates.
   - `app/build.gradle.kts` & `gradle/libs.versions.toml`: preserve `unitTests.isReturnDefaultValues = true`, `brotli-dec`, and `junit`.
   - `app/src/main/AndroidManifest.xml`: preserve `android:largeHeap="true"` and offline permission removals.
   - `MainActivity.kt`, `MediaActivity.kt`, `ViewPagerActivity.kt`, `PhotoVideoActivity.kt`, `BaseViewerActivity.kt`, `SettingsActivity.kt`, `PhotoFragment.kt`, `VideoFragment.kt`, `VideoPlayerActivity.kt`: keep custom hooks documented in the four subsystem skills intact.
   - `DirectoryAdapter.kt` / `MediaAdapter.kt`: keep monotonic selection key maps (never revert to `path.hashCode()`).
   - `Config.kt` / `Constants.kt` / `MediumDao.kt` / `GalleryDatabase.kt`: verify version bumps and explicit Room `Migration`s; keep custom note settings and `MediumDao` methods.
3. Preserve each file's existing EOL style—do not reformat untouched upstream files.
4. Do **not** regenerate or add entries to `app/detekt-baseline.xml` or `app/lint-baseline.xml` to hide merge regressions.

## Verification
Run all checks before concluding:
```powershell
.\gradlew.bat :app:testFossDebugUnitTest :app:detekt :app:lintFossDebug :app:assembleFossDebug
```
Optionally verify `:app:assembleFossRelease` when R8/dependency/AGP versions changed.

If any documented invariant or entry point changed during the merge, update the matching skill under `.agents/skills/` in the same task, then inspect `git status` and commit/finalize cleanly on `custom`.
