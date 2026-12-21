# NoteIt

A Flexcil- and Notion-inspired native Android handwriting & PDF note-taking app built with **Kotlin + Jetpack Compose + Material 3**, featuring direct **Google Drive sync** and zero external backend servers.

## Features
- **Smooth low-latency handwriting**: Fountain, Ballpoint, Brush, Pencil & Highlighter with pressure/velocity sensitivity, Catmull-Rom smoothing, `MotionEventPredictor`, palm rejection, stylus tail/button eraser, hold-to-snap shapes, lasso selection, partial stroke eraser, multi-touch zoom/pan, and laser pointer.
- **Notion-style structured blocks & page templates**: Headings (H1–H3), Callouts with emoji icons, Quotes, interactive Tabs, 2/3-Column boards, collapsible Toggles, 10-color Notion backgrounds, and 6 one-tap page templates (**Study Guide**, **Meeting Notes**, **Cornell + Callouts**, **3-Column Board**, **Tabbed Project Hub**, **Reading & Quotes**).
- **Flexcil-style Split Screen & Floating Popup Notes**: Open two notes side-by-side (or two pages of the same notebook), mirror **Live Synced Blocks** across files, and create clickable **Jump-Back Reference Links** (`↗ Source · p.X`).
- **PDF import, annotation & export**: Annotate multi-page PDFs and export/share crisp vector-rendered PDFs.
- **Samsung Notes–grade Google Drive sync**: Syncs nested folders (with colors/icons/moves), `.noteit.json` notebooks, embedded images, original `.source.pdf` backgrounds, readable `.pdf` backups, saved pen presets, and live synced blocks directly to `My Drive / NoteIt/`.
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
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` (e.g., `versionCode = 3`, `versionName = "1.0.2"`).
2. Run `./gradlew assembleDebug` on the same machine so the APK uses the same signing key (users update in place without losing notes or breaking Google Drive OAuth).
3. Create a new release at [github.com/Swapno0/NoteIt/releases/new](https://github.com/Swapno0/NoteIt/releases/new):
   - Tag: e.g. `v1.0.2`
   - Attach `app/build/outputs/apk/debug/app-debug.apk`
   - Click **Publish release**.
4. Everyone using NoteIt automatically sees the update banner in the Library (and in **Settings → App Updates**) and can download & install in one tap.

## Docs
- [GOOGLE_DRIVE_SETUP.md](GOOGLE_DRIVE_SETUP.md) — Google Cloud OAuth setup instructions
- [PRIVACY.md](PRIVACY.md) — Privacy Policy
