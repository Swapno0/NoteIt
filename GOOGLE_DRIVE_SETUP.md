# Google Drive Sync Setup for NoteIt

NoteIt syncs your folders, handwritten notebooks (`.noteit.json` with embedded images), and optional readable PDF backups directly into a **visible `NoteIt/` folder** inside your Google Drive (`My Drive / NoteIt`).

It uses the least-privilege `https://www.googleapis.com/auth/drive.file` OAuth scope, so NoteIt can only access files and folders it creates or opens.

## Step 1: Create a Google Cloud Project & Enable Drive API
1. Go to [Google Cloud Console](https://console.cloud.google.com/).
2. Create a new project (e.g. **NoteIt Android**).
3. Navigate to **APIs & Services → Library**, search for **Google Drive API**, and click **Enable**.

## Step 2: Configure the OAuth Consent Screen
1. Go to **APIs & Services → OAuth consent screen**.
2. Choose **External** (or Internal for Workspace).
3. Fill in the app name (`NoteIt`), user support email, and developer contact email.
4. On the **Scopes** step, add:
   - `https://www.googleapis.com/auth/drive.file`
5. Add your Google email address under **Test users** (while the app is in Testing mode).

## Step 3: Get Your App's SHA-1 Fingerprint
For a **debug** build, run:
```bash
keytool -list -v -keystore ~/.android/debug.keystore \
  -alias androiddebugkey -storepass android -keypass android | grep SHA1
```
For a **release** build, replace `~/.android/debug.keystore` with your release keystore path and alias.

## Step 4: Register an Android OAuth 2.0 Client ID
1. Go to **APIs & Services → Credentials → Create Credentials → OAuth client ID**.
2. Select **Application type: Android**.
3. Enter:
   - **Package name:** `com.noteit.app`
   - **SHA-1 certificate fingerprint:** the SHA-1 from Step 3.
4. Click **Create**.

*(No secret key needs to be bundled inside the APK — Google Play Services verifies your app by package name + SHA-1 fingerprint.)*

## Step 5: Connect Inside NoteIt
1. Open **NoteIt → Settings → Google Drive Sync**.
2. Tap **Connect Google Drive** and sign in with your Google account.
3. Grant access to Drive files created by NoteIt.
4. NoteIt will automatically create `My Drive / NoteIt`, mirror your folder hierarchy, upload `.noteit.json` notebook files (plus optional `.pdf` backups), and sync every 30 minutes when online.

## Troubleshooting
- **Error code `10` (DEVELOPER_ERROR):** The SHA-1 fingerprint or package name (`com.noteit.app`) in Google Cloud Console does not match the APK signing key. Double-check both values and wait 2–5 minutes after saving.
- **Unauthorized (`401`):** NoteIt automatically clears the expired token; tap **Sync Now** again or sign out and reconnect in Settings.
- **Conflicts:** If you edit the same note offline on two devices, NoteIt never overwrites your work — it saves your local edits as `<Notebook Title> (Conflict)` and downloads the remote version alongside it.
