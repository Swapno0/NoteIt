# Privacy Policy for NoteIt

**Last updated:** December 30, 2026

NoteIt is an Android note-taking application designed around local-first privacy.

## Data Storage
- **Local storage:** All folders, notebooks, typed documents, databases, calendar events, handwritten strokes, shapes, Notion-style blocks, text boxes, inserted images, audio recordings, and imported PDFs are stored locally on your device inside the app's private storage.
- **No developer backend:** NoteIt does **not** operate any backend server, database, analytics, advertising SDK, or tracking service. Your notes are never sent to the developer or any third party.

## Google Drive Sync (Optional)
If you choose to connect your Google account to enable Google Drive sync:
- NoteIt requests two least-privilege Google Drive OAuth scopes:
  - **`https://www.googleapis.com/auth/drive.appdata`** — gives NoteIt private, app-specific storage (`appDataFolder`) in your Google Drive used to sync editable notebooks, typed documents, folders, PDF backgrounds, databases, calendar events, pen presets, synced blocks, and sync history.
  - **`https://www.googleapis.com/auth/drive.file`** — allows NoteIt to access only files it creates when reading/migrating legacy backups or user-created visible exports in `My Drive / NoteIt/`.
- NoteIt cannot read, modify, or delete any other files in your Google Drive.
- Your Google account email is stored locally on your device solely to display your signed-in account and request OAuth tokens from Google Play Services.
- You can disconnect Google Drive at any time from **Settings → Google Drive Sync → Sign Out**, and you can revoke access anytime from your Google Account permissions page.

## Data Deletion
- Deleting notes or uninstalling NoteIt removes all local data stored on your device.
- Synced data stored in Drive's hidden `appDataFolder` can be removed by clearing NoteIt's app data from your Google Drive settings (**Google Drive → Settings → Manage apps → NoteIt → Options → Delete hidden app data**). Any legacy visible files in `My Drive / NoteIt/` remain until you delete them directly from Drive.

## Contact
For questions about this privacy policy or NoteIt, please contact: `swapno2003@gmail.com` or visit https://github.com/Swapno0/NoteIt.
