# AGENTS.md — Gallery (Custom Fossify Gallery Fork)

Essential rules for working in this repository. Detailed subsystem invariants live in on-demand skills under `.agents/skills/` so this file stays lean and fast across conversations.

## 1. Repository Context & Core Principles

- **App**: Custom fork of Fossify Gallery (`org.fossify.gallery`), actively developed on `custom` and periodically merged with upstream release tags from `upstream/main`.
- **Source of truth**: Read `gradle.properties` (`APP_ID`, `VERSION_NAME`, `VERSION_CODE`), `gradle/libs.versions.toml` (all dependency/SDK/toolchain versions), `app/build.gradle.kts`, and `app/src/main/AndroidManifest.xml` directly instead of assuming cached numbers.
- **Offline & privacy-first**: Keep the app offline. `ACCESS_NETWORK_STATE` and `CAMERA` are explicitly removed in `AndroidManifest.xml`, and `App.kt` installs a no-op network downloader on `Picasso`.
- **Real-world library scale**: Expect ~180k+ media items across 1,200+ nested subfolders, including files synced directly on disk (e.g., Syncthing) without MediaStore notifications. Avoid `O(N²)` scans (like `ArrayList.contains()` on path lists), unindexed recursive crawls, and MediaStore-only assumptions.
- **Upstream-merge-friendly**: Keep diffs minimal and scoped to the task. Do not reformat or alter line endings in untouched upstream files.

## 2. Subsystem Skills (Read Before Editing)

Load the matching skill before modifying code in that area (natively discovered by Antigravity and linked here for portability across tools):

| Area / files | Skill |
|---|---|
| Embedded notes, binary metadata writers (`ImageExifPatcher`, `ExifUtils`, `JxlMetadataHelper`, `Mp4MetadataHelper`, `MkvMetadataHelper`, `IsoBoxUtils`), `MediaNoteHelper`, note bottom sheet / CAB actions, `noteIgnoredFolders` | [media-notes-metadata](.agents/skills/media-notes-metadata/SKILL.md) |
| `MediaCaptionView`, `CaptionScrollView`, `MediaCaptionPositionHelper`, `BaseViewerActivity` notch/cutout insets, hold gesture passthrough, note caption settings (`NoteCaptionHeightDialog`, `SettingsActivity`) | [caption-overlay-insets](.agents/skills/caption-overlay-insets/SKILL.md) |
| MJPEG/MPNG playback & thumbnails (`MjpegMatroskaExtractor.java`, `mjpeg/`, `SvgModule`), `Mp4Recoverer`, `PropertiesDialog` wrapper, ExoPlayer setup in `VideoFragment` / `VideoPlayerActivity` | [mjpeg-mpng-playback](.agents/skills/mjpeg-mpng-playback/SKILL.md) |
| Fast scanning, `ShowAllCache`, delta sync, `.nomedia` caching, `String.getDistinctPath()`, sorting tie-breakers, `GalleryDatabase` / `MediumDao`, folder-view default navigation, adapter selection keys, recycle bin timestamps | [scanning-cache-db](.agents/skills/scanning-cache-db/SKILL.md) |
| Merging new upstream `FossifyOrg/Gallery` release tags into `custom` | [upstream-merge](.agents/skills/upstream-merge/SKILL.md) |

## 3. Cross-Cutting Invariants (Do Not Break)

- **Sync sibling surfaces**:
  - Video player changes (`ExoPlayer`, renderers, extractors, hold gesture) must update **both** `VideoFragment.kt` and `VideoPlayerActivity.kt`.
  - Viewer note/caption changes must check `ViewPagerActivity`, `PhotoVideoActivity`, `PhotoFragment`, `VideoFragment`, and `VideoPlayerActivity`.
- **Multi-layer consistency**: Media writes/mutations must preserve `lastModified` (disk + MediaStore) and keep `MediumDao`, `MediaActivity.mMedia`, `ShowAllCache`, and `MediaNoteHelper.noteCache` coherent.
- **No hashCode adapter keys**: Never replace the monotonic selection key maps in `DirectoryAdapter` / `MediaAdapter` with `path.hashCode()`.
- **Viewer OOM/leak & GIF safety**: `AndroidManifest.xml` sets `android:largeHeap="true"`. In `PhotoFragment.onDestroyView`, call `binding.subsamplingView.recycle()` unconditionally, and guard `Glide.with(requireContext()).clear(...)` with `context != null && activity?.isDestroyed == false`. Preserve GIF start-from-beginning handling in `PhotoFragment`.
- **Explicit Room migrations**: Any `GalleryDatabase` schema change requires bumping the version and adding an explicit `Migration`.
- **Threading & lifecycle safety**: Keep disk I/O, metadata patching, DB/MediaStore queries, and bitmap decoding off the main thread (`ensureBackgroundThread` or bounded executors). Guard async UI callbacks with `isAdded`, `isDestroyed`, `isFinishing`, and use `applicationContext` for long-lived tasks.

## 4. Build & Verification (Windows PowerShell)

Use `.\gradlew.bat` (Gradle config cache, parallel builds, and caching are enabled; `foss` and `gplay` flavors exist; `unitTests.isReturnDefaultValues = true` enables pure-JVM unit tests without Robolectric; CI runs `:app:testFossDebugUnitTest`):

```powershell
.\gradlew.bat :app:testFossDebugUnitTest   # Pure-JVM unit tests (CI task)
.\gradlew.bat :app:detekt                  # Static analysis (maxIssues: 0, baseline: app/detekt-baseline.xml)
.\gradlew.bat :app:lintFossDebug           # Android lint (abortOnError: true, baseline: app/lint-baseline.xml)
.\gradlew.bat :app:assembleFossDebug       # Debug APK build to verify compilation/wiring/resources
```

Pick `:app:testFossDebugUnitTest`, `:app:detekt`, and `:app:lintFossDebug` proportional to the change (tests for helper/logic edits, `detekt` for Kotlin edits, `lintFossDebug` for resources/manifest/threading/permissions/Media3 opt-ins), and **always run `:app:assembleFossDebug` at the end** of code changes to verify compilation, wiring, and resources. Skip only for doc-only or read-only tasks. After building, if an Android device is connected via `adb devices` (`device` state), install the debug build (`:app:installFossDebug` or `adb install -r` on the built `fossDebug` APK); otherwise skip without failing.

### Static analysis & lint constraints
- **Baselines**: Do **not** regenerate or add new entries to `app/detekt-baseline.xml` or `app/lint-baseline.xml`—fix issues introduced by your changes.
- **Detekt (`detekt.yml`)**: `maxIssues: 0`, `MaxLineLength: 120` (stricter than `.editorconfig`'s 160), `LongMethod: 120`, `LongParameterList: 10` (8 for constructors, defaults ignored), `ReturnCount: 4` (guard clauses/tests excluded), `MagicNumber` (only `-1, 0, 1, 2, 42, 1000` ignored). Low-level binary parsers may use targeted `@Suppress(...)` matching existing helpers.
- **Lint (`lint.xml`, fatal errors)**: `ExportedReceiver`, `ExportedService`, `ExportedContentProvider`, `MissingPermission`, `NotificationPermission`, `UnsafeOptInUsageError`, `StringFormatMatches`/`Invalid`/`Count`, `Range`, `CheckResult`, `WrongThread`, `Recycle`, `StaticFieldLeak`, `UseRequireInsteadOfGet`, `ClickableViewAccessibility`.
- **Non-transitive R**: Always reference commons resources as `org.fossify.commons.R.*`.
- **Media3 opt-in**: Use `@OptIn(UnstableApi::class)` (Kotlin) or `@UnstableApi` (Java) for unstable Media3 APIs.

## 5. Conventions

- **Formatting**: UTF-8, 4-space indentation, trailing newline, Kotlin star import threshold `5`, max `120` chars/line in Kotlin. Match existing file EOL when editing upstream files; prefer LF for new files.
- **Strings**: Add new user-facing strings only in `app/src/main/res/values/strings.xml` (do not edit `values-*` translation directories).
- **Honest runtime verification**: For behavior requiring a real Android device (MJPEG/MPNG loop smoothness, notch/cutout geometry, caption hold gesture, SD/OTG SAF writes, recycle bin, `ShowAllCache` delta sync), explicitly list the manual device checks not exercised by JVM tests or builds.

### Git & commits
- Commit on the active working branch (`custom`) once a task's changes are verified—do not commit directly to `main`, amend pushed commits, or push/force-push unless explicitly asked. Skip committing only when the user asks not to commit or the task is read-only.
- Keep commits atomic and scoped to one logical change. Stage explicit paths (`git add <files>`) rather than blind `git add -A` / `git add .`, and never commit `.vscode/`, `keystore.properties`, `fastlane/report.xml`, or build outputs.
- Inspect `git status` and `git diff --staged` before committing to rule out stray edits, unintended line-ending flips, temporary debug logs, or baseline modifications.
- Write clear, concise, imperative commit subjects describing *what* and (when helpful) *why*—matching recent history (e.g., `Fix selection count and collisions by assigning unique adapter keys`), avoiding vague messages like `fix` or `update`. Add a brief body for non-obvious trade-offs or device-test gaps.

## 6. Keeping These Docs Current

- When adding a new major subsystem, create a focused `.agents/skills/<kebab-name>/SKILL.md` (with `name` + `description` YAML frontmatter) and add one row to Section 2 above.
- When changing a documented invariant or renaming/removing a referenced entry point, update the matching skill in the same task.
- Avoid duplicating volatile details (dependency patch versions, `VERSION_NAME`/`VERSION_CODE`, full file listings, or numeric defaults) when the code/config is the source of truth.
