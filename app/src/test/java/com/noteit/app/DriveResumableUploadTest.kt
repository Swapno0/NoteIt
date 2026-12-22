package com.noteit.app

import com.noteit.app.sync.GoogleDriveApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveResumableUploadTest {

    @Test
    fun chunkSizeIsMultipleOfDrive256KiBGranularity() {
        assertEquals(0, GoogleDriveApiClient.RESUMABLE_CHUNK_SIZE % (256 * 1024))
    }

    @Test
    fun parseResumableRangeEndHandlesValidAndInvalidHeaders() {
        assertEquals(4_194_303L, GoogleDriveApiClient.parseResumableRangeEnd("bytes=0-4194303"))
        assertEquals(0L, GoogleDriveApiClient.parseResumableRangeEnd("bytes=0-0"))
        assertEquals(12_345L, GoogleDriveApiClient.parseResumableRangeEnd("  bytes=100-12345  "))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd(null))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd(""))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd("   "))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd("bytes=0-"))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd("invalid"))
        assertNull(GoogleDriveApiClient.parseResumableRangeEnd("bytes=0--5"))
    }
}
