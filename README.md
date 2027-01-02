# NoteIt

A Flexcil- and Notion-inspired native Android handwriting & PDF note-taking app built with **Kotlin + Jetpack Compose + Material 3**, featuring direct **Google Drive sync** and zero external backend servers.

## Features
- **Smooth low-latency handwriting**: Fountain, Ballpoint, Brush, Pencil & Highlighter with pressure/velocity sensitivity, Catmull-Rom smoothing, `MotionEventPredictor`, palm rejection, stylus tail/button eraser, hold-to-snap shapes, lasso selection, partial stroke eraser, multi-touch zoom/pan, and laser pointer. Select **Change Style**, choose a pen, color and thickness, then brush across existing handwriting. Undo reverses one sweep at a time.
- **Notion-style structured blocks & page templates**: Headings (H1–H3), Callouts with optional emoji icons, Quotes, interactive Tabs, 2/3-Column boards, collapsible Toggles, 10-color Notion backgrounds, and 6 one-tap page templates (**Study Guide**, **Meeting Notes**, **Cornell + Callouts**, **3-Column Board**, **Tabbed Project Hub**, **Reading & Quotes**).
- **Flexcil-style Split Screen & Floating Popup Notes**: Open two notes side-by-side (or two pages of the same notebook), mirror **Live Synced Blocks** across files, and create clickable **Jump-Back Reference Links** (`↗ Source · p.X`). The secondary pane has its own light and dark modes. Fullscreen hides its toolbar.
- **PDF import, annotation & export**: Annotate multi-page PDFs and export/share crisp vector-rendered PDFs.
- **Google Drive sync** keeps editable notebooks, typed documents, folders, original PDF backgrounds, databases, calendar events, presets, and synced blocks in private Drive app data (`appDataFolder`, with `drive.file` used only for legacy migration / user-created visible exports). Use the export or share action to make a readable PDF.
- **Built-in GitHub Releases updater**: Check, download, and install updates right from **Settings → App Updates**.

## Build Locally
```bash
export JAVA_HOME="$HOME/.local/jdk-17"
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

./gradlew testDebugUnitTest assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

## How to Release an Update to All Users (Free via GitHub Releases)
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` (e.g., `versionCode = 48`, `versionName = "1.0.47"`).
2. Configure your persistent release signing keystore (so users update in place without losing notes or breaking Google Drive OAuth) using either a git-ignored `keystore.properties` file at the repo root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or the environment variables `NOTEIT_KEYSTORE_PATH`, `NOTEIT_KEYSTORE_PASSWORD`, `NOTEIT_KEY_ALIAS`, and `NOTEIT_KEY_PASSWORD`.
3. Build a **signed release APK** with R8 minification & resource shrinking (do **not** ship `app-debug.apk`):
   ```bash
   ./gradlew assembleRelease
   ```
   Copy `app/build/outputs/apk/release/app-release.apk` to e.g. `NoteIt-v1.0.47.apk` and optionally generate a SHA-256 checksum file:
   ```bash
   sha256sum NoteIt-v1.0.47.apk > NoteIt-v1.0.47.apk.sha256
   ```
4. Create a new release at [github.com/Swapno0/NoteIt/releases/new](https://github.com/Swapno0/NoteIt/releases/new):
   - Tag: e.g. `v1.0.47`
   - Attach `NoteIt-v1.0.47.apk` (or `app-release.apk`) and optionally `NoteIt-v1.0.47.apk.sha256`
   - Click **Publish release**.
5. Everyone using NoteIt automatically sees the update banner in the Library (and in **Settings → App Updates**) and can download, verify, and install in one tap.

## Docs
- [GOOGLE_DRIVE_SETUP.md](GOOGLE_DRIVE_SETUP.md) — Google Cloud OAuth setup instructions
- [PRIVACY.md](PRIVACY.md) — Privacy Policy

### Typed documents and PDF text tools

Open **Documents** in the library sidebar or create a document directly from the **+**
button in **Home** or any folder (shown in order: Folders, Notebooks, Documents, Databases).
Documents share the main editor tab bar with notebooks and PDFs, and cannot be selected
as split/popup handwriting notebooks. Use **+ Block** or type `/` in an empty
block: `/h1`, `/h2`, `/h3`, `/bullet`, `/number`, `/todo`, `/toggle`, `/divider`, `/image`,
`/audio`, `/toc`, `/2col`, `/3col`, or `/text`. Drag column dividers to resize (double-tap
to reset). Documents support grid and list views with flat page covers distinct from
handwritten notebooks. Enter continues a list; Enter in an empty list item returns
to a paragraph. Tab and Shift+Tab indent/outdent (touch buttons are also available).
Enter after a toggle creates a child; collapsing the toggle hides its descendants.

Keyboard shortcuts: Ctrl/Cmd+B and I format the selection (supports `**bold**`, `*italic*`,
`_italic_`, and `***bold italic***`), Ctrl+Alt+0 returns to text,
Ctrl+Alt+1/2/3 changes heading level, Ctrl+Shift+4 selects to-do, Ctrl+Shift+7/8/9 selects
numbered/bulleted/toggle lists, and Ctrl/Cmd+Z / Shift+Z / Y undo/redo.
Basic Markdown prefixes work at the beginning of a block. The toolbar changes the
selected block's text/background color and the document's cover/page background.
The table of contents follows headings and navigates to them.

Audio is microphone recording only (no transcription). Recording and playback stop
when changing document tabs, leaving Documents, or backgrounding the app. The recorder
streams AAC into a local `.m4a` file; playback is prepared only after Play is tapped.
Images are sampled on import and displayed lazily. Only the active document body and
bounded undo history remain loaded; tab IDs and positions are lightweight metadata.

Documents save atomically under app-private `files/documents`, with separate files in
`attachments`. Drive sync uses the existing private **appDataFolder**, uploading media
before immutable document revision records. Unchanged media isn't re-uploaded. Concurrent
edits retain conflict copies. Revision records and referenced media are retained as history;
there is no automatic remote history/media compaction yet. Sync downloads attachments to
storage, but does not decode images or prepare audio players. The existing handwriting
editor sync gate also covers document transfers; transfers check it between chunks.

For PDF text, use **Search PDF text** in either editor's toolbar, or finger-long-press a
printed word. Selection offers Copy and word-range extension. Search processes at most
40 notebook pages or 50 matches per batch; **Next results** continues without accumulating
all results in RAM. Cancel, changing editor tabs, or closing the pane stops pending work.
PDFium text extraction supports the app's Android 8+ baseline and uses file descriptors,
not full-file byte arrays. No OCR is included: image-only scans have no searchable text.
Existing PDF rendering resolutions and pen drawing paths are unchanged.

Validation: JVM tests cover block structure, numbering, Markdown cursor mapping, serialized
media/color references, and concurrent revision graphs. `PdfTextServiceDeviceTest` generates
a small searchable PDF and verifies bounded batches and selection coordinates on a device.
Real-device recording, Drive interoperability, and handwriting frame-time/RAM measurements
remain necessary before claiming a performance improvement or unchanged pen latency.
