package com.noteit.app

import com.noteit.app.ui.library.SortOption
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortOptionTest {

    @Test
    fun fromStoredNameRoundTripsAllEntries() {
        SortOption.entries.forEach { option ->
            assertEquals(option, SortOption.fromStoredName(option.name))
        }
    }

    @Test
    fun fromStoredNameFallsBackToUpdatedForMissingOrUnknownValues() {
        assertEquals(SortOption.UPDATED, SortOption.fromStoredName(null))
        assertEquals(SortOption.UPDATED, SortOption.fromStoredName(""))
        assertEquals(SortOption.UPDATED, SortOption.fromStoredName("UNKNOWN"))
    }
}
