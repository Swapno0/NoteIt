package com.noteit.app

import com.noteit.app.update.AppUpdateManager
import com.noteit.app.update.AppVersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionComparatorTest {

    @Test
    fun detectsNewerNumericVersions() {
        assertTrue(AppVersionComparator.isNewer("v1.0.2", "1.0.1"))
        assertTrue(AppVersionComparator.isNewer("1.10.0", "1.2.0"))
        assertTrue(AppVersionComparator.isNewer("V2.0", "1.9.9"))
        assertTrue(AppVersionComparator.isNewer("v1.2.0-beta", "1.1.9"))
    }

    @Test
    fun rejectsEqualOrOlderVersions() {
        assertFalse(AppVersionComparator.isNewer("v1.0.1", "1.0.1"))
        assertFalse(AppVersionComparator.isNewer("1.0.1", "1.0.1"))
        assertFalse(AppVersionComparator.isNewer("1.0.0", "1.0.1"))
        assertFalse(AppVersionComparator.isNewer("v1.2", "1.2.0"))
    }

    @Test
    fun handlesMalformedInputsSafely() {
        assertFalse(AppVersionComparator.isNewer("", "1.0.1"))
        assertFalse(AppVersionComparator.isNewer("nightly", "1.0.1"))
        assertFalse(AppVersionComparator.isNewer("v1.2.0", "invalid"))
    }

    @Test
    fun toleratesDotAfterVersionPrefix() {
        assertEquals("1.0.3", AppVersionComparator.normalize("v.1.0.3"))
        assertTrue(AppVersionComparator.isNewer("v.1.0.4", "1.0.3"))
    }

    @Test
    fun parsesTagFromGitHubReleaseRedirectUrl() {
        assertEquals(
            "v1.0.20",
            AppUpdateManager.parseTagFromReleaseUrl("https://github.com/Swapno0/NoteIt/releases/tag/v1.0.20")
        )
        assertEquals(
            "v1.0.20",
            AppUpdateManager.parseTagFromReleaseUrl("https://github.com/Swapno0/NoteIt/releases/tag/v1.0.20/?ref=latest")
        )
        assertNull(AppUpdateManager.parseTagFromReleaseUrl("https://github.com/Swapno0/NoteIt/releases"))
        assertNull(AppUpdateManager.parseTagFromReleaseUrl(null))
    }

    @Test
    fun parsesApkUrlFromExpandedAssetsHtml() {
        val singleAssetHtml = """
            <ul>
              <li><a href="/Swapno0/NoteIt/releases/download/v1.0.20/NoteIt-v1.0.20.apk">NoteIt-v1.0.20.apk</a></li>
            </ul>
        """.trimIndent()
        assertEquals(
            "https://github.com/Swapno0/NoteIt/releases/download/v1.0.20/NoteIt-v1.0.20.apk",
            AppUpdateManager.parseApkDownloadUrlFromExpandedAssets(singleAssetHtml)
        )

        val multiAssetHtml = """
            <a href="/Swapno0/NoteIt/releases/download/v1.0.20/app-debug.apk">debug</a>
            <a href="/Swapno0/NoteIt/releases/download/v1.0.20/other.apk">other</a>
        """.trimIndent()
        assertEquals(
            "https://github.com/Swapno0/NoteIt/releases/download/v1.0.20/other.apk",
            AppUpdateManager.parseApkDownloadUrlFromExpandedAssets(multiAssetHtml)
        )

        val debugOnlyHtml = """
            <a href="/Swapno0/NoteIt/releases/download/v1.0.20/app-debug.apk">debug</a>
        """.trimIndent()
        assertNull(AppUpdateManager.parseApkDownloadUrlFromExpandedAssets(debugOnlyHtml, allowDebugFallback = false))
        assertEquals(
            "https://github.com/Swapno0/NoteIt/releases/download/v1.0.20/app-debug.apk",
            AppUpdateManager.parseApkDownloadUrlFromExpandedAssets(debugOnlyHtml, allowDebugFallback = true)
        )

        assertNull(AppUpdateManager.parseApkDownloadUrlFromExpandedAssets("<html>no apk</html>"))
    }
}
