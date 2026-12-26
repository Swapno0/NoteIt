# NoteIt Engine Upgrade Roadmap

Living roadmap tracking the 5 planned upgrades that bring NoteIt to Samsung Notes-level smoothness, safety, and PDF quality while keeping NoteIt's Notion-style features, free Google Drive sync, and small APK size.

**Status legend:** `[ ]` Pending · `[-]` In Progress · `[x]` Done

---

## Step 1: Bulletproof Local Storage & Per-Page Cloud Sync `[x]`

**Plain-English goal:** Make local page saves crash-proof and fast (compact binary instead of verbose plain text), upload pasted photos **once** separately to Google Drive, and upload **only changed pages** instead of re-uploading an entire 100-page notebook after every small edit.

### Milestone 1A — Local Storage (Crash-Safe Atomic Writes + Binary-First `.nbin.gz`)
- Replace delete-before-rename writes with POSIX/JVM atomic writes (`FileOutputStream.fd.sync()` + `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` with `REPLACE_EXISTING` fallback). Never delete an existing target before the replacement is safely moved into place.
- Reuse the existing `NIB1` binary format (`PageBinaryCache`) as a stream codec and store canonical pages as GZIP-compressed `.nbin.gz` files (`@file:<pageId>.nbin.gz?v=<nonce>`).
- Keep full backward compatibility for reading inline JSON and legacy `.json.gz` pages — **zero Room schema migration required**.
- Upgrade `saveBitmapAsImage` and `cloneImageFile` to atomic writes.
- Key files:
  - `app/src/main/java/com/noteit/app/model/PageBinaryCache.kt`
  - `app/src/main/java/com/noteit/app/model/PageContentStorage.kt`
  - `app/src/main/java/com/noteit/app/model/NoteModels.kt`
  - `app/src/main/java/com/noteit/app/data/repository/NoteRepository.kt`

### Milestone 1B — Cloud Sync (Separate Drive Photos + Per-Page Delta Manifest v2)
- Split Drive storage per notebook in hidden `appDataFolder` into:
  - `source_pdf` blobs (already uploaded once)
  - `notebook_image` blobs (`img.<notebookId>.<fileName>`, streamed directly from disk — zero Base64)
  - `notebook_page` blobs (`page.<notebookId>.<pageId>.<hash>.nbin.gz`, content-addressed per page)
  - `<notebookId>.manifest.gz` (`NotebookManifestV2`, uploaded **last** with `expectedRevision`)
- Maintain exact SHA-256 fingerprint parity with v1 `.noteit.gz` bundles so migrating existing synced notebooks never causes spurious conflicts.
- Stream-build local manifests one page at a time (peak RAM = 1 page).
- Retain full v1 `.noteit.gz` and legacy `.noteit.json` import compatibility; clean up orphan page/image blobs and superseded v1 files **only after** commit succeeds.
- Purge manifests, v1 bundles, PDFs, page blobs, and image blobs on `NotebookState.PURGED`.
- Key files:
  - `app/src/main/java/com/noteit/app/sync/DriveSyncPlanner.kt`
  - `app/src/main/java/com/noteit/app/sync/NotebookProtocol.kt`
  - `app/src/main/java/com/noteit/app/sync/NotebookSync.kt`

### Verification Criteria
- Unit tests in `PageBinaryCacheTest`, `PageContentStorageTest`, `NotebookProtocolTest`, `DriveSyncPlannerTest`.
- `./gradlew testDebugUnitTest` passes with 0 failures.
- `./gradlew assembleDebug` builds cleanly with 0 errors.

---

## Step 2: Native C++ Strokes + Delta Undo/Redo + Physical RAM Cache Scaling `[x]`

**Plain-English goal:** Keep handwriting strokes inside Google's C++ ink engine (`libink.so`, already bundled) with only a tiny Kotlin ticket, replace full-page Undo snapshots with tiny byte-capped delta commands, and scale GPU/PDF caches to the device's real physical RAM (e.g., 12 GB Galaxy Tab S9 Ultra vs. 4 GB phone).

- **Completed scope:**
  - `CompactStrokePointList` & off-heap direct `ByteBuffer` `PackedStrokePoints` / `NativePointSlabBuilder` (matches exact 28-byte `NIB1` layout, zero ART `StrokePoint` allocation on `.nbin.gz` load, zero-copy raw byte write fast-path).
  - `NativeStrokeInputPoints` zero-copy view directly over Jetpack Ink's native `StrokeInputBatch` with retained `ownedStroke` for zero-tessellation pen-up handoff and post-LRU re-promotion.
  - Kept Disk/Drive storage decoupled in NoteIt's own stable `.nbin.gz` format (protects notes against `androidx.ink` alpha updates).
  - Upgraded `UndoRedoManager` with lossless structural deltas (`NoOp`, `Append`, `RemoveAt`, `ReplaceAt`, `Splice`) via `recordTransition(prev, next)`, real byte budget enforcement, and `trimToBytes()` wired into `EditorViewModel` and `SplitPopupNoteContainer`.
  - Added `DeviceMemoryBudgets` / `DeviceMemoryProfile` scaling from `ActivityManager.MemoryInfo.totalMem` and `isLowRamDevice` (on 12 GB Tab S9 Ultra: 25,000 native ink strokes, 320 MB raster cache, 256 MB PDF cache, 128 MB image cache, 24 MB/100-step undo per page).
  - Step 1 sync polish also completed: live per-notebook / per-page / MB download progress text and automatic cleanup of stale `cache/sync_tmp` files.
- **Key files:** `CompactStrokePoints.kt`, `NativeStrokeInputPoints.kt`, `PageBinaryCache.kt`, `InkStrokeBridge.kt`, `UndoRedoManager.kt`, `DeviceMemoryBudgets.kt`, `NoteItApplication.kt`, `AppContainer.kt`, `PdfPageCache.kt`, `PageContentCache.kt`, `EditorViewModel.kt`, `SplitPopupNoteContainer.kt`, `GoogleDriveApiClient.kt`, `NotebookSync.kt`, `DriveSyncManager.kt`.
- **Verification:** Unit tests in `CompactStrokePointsTest`, `DeviceMemoryBudgetsTest`, `UndoRedoManagerTest`, `PageContentCacheTest` (`269` total tests passed, `0` failures); `assembleDebug` (`BUILD SUCCESSFUL`); installed via `adb install -r` on Galaxy Tab S9 Ultra (`R52W70G3PAM`).

---

## Step 3: Hybrid `512×512` GPU Page Tiles `[x]`

**Plain-English goal:** Deliver Samsung Notes-level 120 Hz zoom/scroll on dense handwritten pages and PDFs while keeping light handwritten pages pure-vector with zero blur pop-in.

- **Completed scope:**
  - **Hybrid Smart Mode (`PageTileMath`):** Light ink pages (`< 400` strokes, no PDF) stay pure vector `RenderNode`s (0% blur while pinching). PDFs & heavy pages (`≥ 400` strokes) use `512×512` GPU tiles across discrete `1x / 2x / 4x` zoom buckets with viewport-generation cancellation of stale jobs and center-outward tile ordering.
  - **PDF tile rendering:** Added `PdfPageCache.renderTileBlocking(...)` so PDFs zoom sharply into crisp `512×512` tiles instead of stretching a single full-page bitmap.
  - **Pen-up & Edit (`TileInvalidationPlanner` + `PageTileCache`):** Fast copy-on-write stamp of 1–4 newly appended regular ink strokes onto touched tiles; highlighter strokes, erases, undos, redos, and shape/image edits mark only the overlapping tiles dirty and repaint in exact layer order. Editing Notion blocks or text boxes causes zero tile redraws.
  - **Safeguards:**
    - Stroke-width padding (`strokeWidth * 1.5 + 6`) + integer screen-pixel snapping (`snapTileScreenRect`) + non-AA bitmap blitting (zero hairline tile seams at fractional zooms).
    - Two-layer split: Layer 0 static tiles (images → highlighters → shapes → ink) below, Layer 1 live crisp vector Notion blocks (`blocksLayerNode`) & text boxes (`textLayerNode`) above.
    - Strict software-canvas firewall: GPU tiles only draw when `canvas.isHardwareAccelerated`; Region Capture & PDF Export continue rendering directly from source-of-truth vector strokes.
    - Physical-RAM-scaled budget via `DeviceMemoryBudgets.pageTileCacheBytes` (`256 MB` on 12 GB Tab S9 Ultra, `48 MB` on 4 GB phone) + `onTrimMemory()` support + Developer Diagnostics toggle (`Show GPU tile grid overlay`) in Settings.
- **Key files:** `PageTileMath.kt`, `PageTileCache.kt`, `PdfPageCache.kt`, `HandwritingCanvasView.kt`, `DeviceMemoryBudgets.kt`, `AppContainer.kt`, `NoteItApplication.kt`, `NotebookPages.kt`, `EditorScreen.kt`, `SplitPopupNoteContainer.kt`, `UserPreferencesRepository.kt`, `SettingsViewModel.kt`, `SettingsScreen.kt`.
- **Verification:** Unit tests in `PageTileMathTest` and `DeviceMemoryBudgetsTest` (`277` total tests passed, `0` failures); `assembleDebug` (`BUILD SUCCESSFUL`); installed via `adb install -r` on Galaxy Tab S9 Ultra (`R52W70G3PAM`).

---

## Step 4: PDF Engine Polish `[x]`

**Plain-English goal:** Close the remaining real-world textbook & study PDF gaps with Samsung Notes without adding APK bloat (reusing `libpdfium.so` already bundled in NoteIt + pure-Java `pdfbox-android` excluding `org.bouncycastle`).

- **Completed scope:**
  - **Table of Contents (chapter outline tree):** Added `PdfTextService.loadOutline(...)` using bundled `libpdfium.so` (`doc.getTableOfContents()`) with depth/node/cycle guards, multi-PDF grouping, `PdfNavigationHelper` flattening/filtering/active-chapter tracking, `PdfOutlineButton`, and `PdfOutlineDialog` (in editor top bar, Page Options, and Page Overview).
  - **Clickable internal & external PDF links:** Added `PdfTextService.loadPageLinks(...)` (bounded LRU cache, embedded PDF link annotations + plain-text URLs via `loadWebLink()`), safe URI normalization (strips NUL padding, allows `http`/`https`/`mailto`, upgrades `www.`), `PdfExternalLinkDialog` (Open/Copy/Cancel), and auto-dismissing `PdfJumpBackChip` ("Back to p. X") after internal link jumps. Works in both primary and split/popup panes.
  - **Dark Mode PDF reading toggle:** Added hue-preserving soft-charcoal filter (`PdfDarkModeFilter`, white → `#17191D`, black → `#E6E8EC`, diagrams keep hue), persisted `pdfDarkMode` DataStore preference, 1-tap top bar & Page Options toggle, dark-mode-isolated GPU tile caching (`TileKey.darkMode` + `evictPdfTiles()`), and Page Overview thumbnail filter. Strictly never inverts user ink, highlighters, shapes, Notion blocks, text boxes, Region Capture snippets, or exported PDFs.
  - **Vector-preserving PDF export:** Added `com.tom-roush:pdfbox-android:2.0.27.0` (excluding `org.bouncycastle`, ~+3 MB debug APK) and upgraded `PdfExportManager` with temp-file-backed `LayerUtility` composition that imports original vector PDF pages, stamps transparent vector annotation overlays with full CropBox + `/Rotate` (`0°/90°/180°/270°`) alignment (`PdfOverlayTransform`), supports mixed notebooks (inserted NoteIt pages), and safely falls back to the raster path before writing to `outputStream` on unsupported/encrypted PDFs.
- **Key files:** `app/build.gradle.kts`, `PdfNavigationModels.kt`, `PdfDarkModeFilter.kt`, `PdfOverlayTransform.kt`, `PdfTextService.kt`, `PdfTextTools.kt`, `PdfExportManager.kt`, `UserPreferencesRepository.kt`, `PageTileCache.kt`, `HandwritingCanvasView.kt`, `EditorScreen.kt`, `PageOverviewDialog.kt`, `SplitPopupNoteContainer.kt`.
- **Verification:** Unit tests in `PdfNavigationModelsTest`, `PdfDarkModeFilterTest`, `PdfOverlayTransformTest`, `PdfVectorExportTest` (`296` total tests passed, `0` failures, `0` errors); `assembleDebug` (`BUILD SUCCESSFUL`, `52 MB`); installed via `adb -s R52W70G3PAM install -r` (`Success`).

---

## Step 5: Unify Primary, Split-Screen & Floating Popup into ONE Editor `[x]`

**Plain-English goal:** Retire the duplicated 2,152-line `SplitPopupNoteContainer.kt` so Primary, Split-Screen, and Floating Popup all run on the exact same upgraded editor engine and share caches cleanly.

- **Completed scope (Option A — Primary owns front buffer):**
  - **Shared app-wide editor resources (`SharedEditorResources` + `EditorPanePolicy`):** Replaced duplicated per-pane caches, dirty sets, fingerprints, and IO/decode dispatchers with one shared `SharedEditorResources` store on `AppContainer` (`1200px` shared raster keys, monotonic revision-safe dirty tracking, live in-memory cross-pane mutation bus, and reference-counted PDF/active-page registry `SharedPaneRegistry`).
  - **Unified `EditorViewModel` across all roles:** Powers `PRIMARY`, `SPLIT_SECONDARY`, and `POPUP_SECONDARY` with primary-only side-effect guards (tab bar updates, Drive sync gate, `touchOpened`), instant same-notebook live sync without self-echo, pending page jumps, `appendExternalBlock`, and shared `insertCapturedImage`.
  - **Option A Front-Buffer Ownership:** Strictly ONE hardware front-buffered `InProgressStrokesView` (`enableFrontBuffer = true`), locked to `EditorPaneRole.PRIMARY`. Split & Popup stay on the 120 Hz unbuffered vector live-ink path with zero SurfaceView churn or handoff flicker.
  - **Priority-Based Prefetching:** `onPaneInteraction` focus tracking gives the active pane full directional prefetch while trimming resting siblings to `±1` decode neighbors and disabling idle notebook warmup.
  - **Full Feature Parity in `UnifiedSecondaryPane`:** Retired `SplitPopupNoteContainer.kt`; Split & Popup now gain all 5 ink pens, all saved presets, delta per-page Undo/Redo, PDF Table of Contents (`PdfOutlineButton`/`PdfOutlineDialog`), PDF internal-link `PdfJumpBackChip`, Dark Mode PDF overview thumbnails, and surviving state across Split ↔ Popup toggles.
- **Key files:** `EditorPanePolicy.kt`, `SharedEditorResources.kt`, `UnifiedSecondaryPane.kt`, `SplitPopupNoteContainer.kt` (deleted), `EditorViewModel.kt`, `EditorScreen.kt`, `EditorToolOptions.kt`, `AppContainer.kt`, `NoteItApplication.kt`, `HandwritingCanvasView.kt`.
- **Verification:** Unit tests in `EditorPanePolicyTest` and updated `EditorToolOptionsTest`; `./gradlew testDebugUnitTest assembleDebug --no-daemon`; installed via `adb -s R52W70G3PAM install -r` (`Success`).

---

## Explicit "Not Doing" Guardrails
- **No full C++ rewrite of the app:** High crash/leak/JNI maintenance risk; Jetpack Ink + GPU tiles cover ~90–95% of the smoothness safely.
- **No single-file `.sdocx`-style ZIP container:** One atomic file per page is far safer against corruption on Android (an issue on 1 page never affects the other 99).
- **No proprietary Samsung `.so` reuse or paid custom sync servers:** Free Google Drive + open-source `libink.so` + `libpdfium.so` deliver the experience cleanly across any Android device.

---

## Progress & Change Log

| Date | Step | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-26 | Roadmap created | Done | Initialized all 5 steps; starting Step 1 (Milestones 1A & 1B). |
| 2026-12-26 | Step 1 (Milestones 1A & 1B) | Done | Implemented crash-safe atomic binary-first `.nbin.gz` local storage and v2 manifest + per-page delta Drive sync with separate images. Verified with `testDebugUnitTest` (257 tests passed, 0 failed) and `assembleDebug` (`BUILD SUCCESSFUL`). |
| 2026-12-26 | Step 1 polish + Step 2 | Done | Added live sync progress (notebook title, page X/Y, MB download) and automatic stale `sync_tmp` cleanup. Implemented `PackedStrokePoints` off-heap slabs, `NativeStrokeInputPoints` zero-copy pen-up wrapper, byte-capped delta `UndoRedoManager`, and physical-RAM `DeviceMemoryBudgets`. Verified with `testDebugUnitTest` (`269` tests passed, `0` failed), `assembleDebug` (`BUILD SUCCESSFUL`), and `adb install -r` on Tab S9 Ultra (`R52W70G3PAM`). |
| 2026-12-26 | Step 3 | Done | Implemented Hybrid `512×512` GPU Page Tiles (`1x/2x/4x` zoom buckets, fast-stamp/dirty-tile invalidation, Layer 1 live blocks/text, PDF tile rendering, software-canvas firewall, and Developer Diagnostics tile-grid overlay toggle). Verified with `testDebugUnitTest` (`277` tests passed, `0` failed), `assembleDebug` (`BUILD SUCCESSFUL`), and `adb install -r` on Tab S9 Ultra (`R52W70G3PAM`). |
| 2026-12-26 | Step 4 | Done | Implemented PDF Engine Polish: Table of Contents outline tree, clickable internal & external PDF links with jump-back chip, hue-preserving Dark Mode PDF reading (ink untouched), and vector-preserving PDF export via `pdfbox-android` (excluding `org.bouncycastle`, APK `52M`). Verified with `testDebugUnitTest` (`296` tests passed, `0` failed), `assembleDebug` (`BUILD SUCCESSFUL`), and `adb install -r` on Tab S9 Ultra (`R52W70G3PAM`). |
| 2026-12-26 | Writing/Erasing Fix | Done | Scoped `PageTileCache` strictly to static `512×512` PDF background tiles (`1x/2x/4x`, Light & Dark Mode) and routed all handwriting, highlighters, shapes, images, Notion blocks, and text boxes (including `≥ 400`-stroke pages and PDF overlays) through synchronous GPU `RenderNode` chunks with an active-editing raster lock (`editingLockedPageId`). Eliminates pen-up blink, cold-tile flashes, autosave raster/tile ping-pong, eraser blank squares, and Dark Mode PDF erase staleness while preserving 120 Hz scrolling and crisp zoomed PDFs. |
| 2026-12-26 | Step 5 (Option A) | Done | Retired `SplitPopupNoteContainer.kt` (2,152 lines) and unified Primary, Split-Screen, and Floating Popup on one `EditorViewModel` + `SharedEditorResources` store (`1200px` shared raster keys, instant in-memory live sync, ref-counted PDF cache cleanup, revision-safe dirty tracking, priority-based prefetching, and Option A front-buffer locked strictly to Primary). Split & Popup gain all 5 ink pens, all presets, delta Undo/Redo, PDF TOC outline, and jump-back chip. |
