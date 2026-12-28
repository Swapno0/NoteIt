package com.noteit.app.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.mergeFolderOrders
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

private val Context.libraryStore by preferencesDataStore(name = "library")

data class SidebarPreferences(val collapsed: Boolean = false, val hidden: Set<String> = emptySet())

// Separate from editor preferences so pen input and tab saves never parse the folder order.
class LibraryPreferences(context: Context) {
    private val store = context.libraryStore
    private val collapsed = booleanPreferencesKey("collapsed")
    private val hidden = stringSetPreferencesKey("hidden")
    private val orderKey = stringPreferencesKey("folder_orders")
    private val sortOptionKey = stringPreferencesKey("sort_option")
    private val gridViewKey = booleanPreferencesKey("grid_view")
    private val documentsGridViewKey = booleanPreferencesKey("documents_grid_view")
    private val json = PageContentSerializer.json

    val sidebar = store.data.map {
        SidebarPreferences(it[collapsed] ?: false, it[hidden].orEmpty())
    }.distinctUntilChanged()

    suspend fun toggleSidebar() {
        store.edit { it[collapsed] = !(it[collapsed] ?: false) }
    }

    suspend fun setHidden(items: Set<String>) {
        store.edit { it[hidden] = items }
    }

    private fun decode(raw: String?): List<FolderOrder> =
        if (raw == null) emptyList() else json.decodeFromString<List<FolderOrder>>(raw)

    val orders = store.data.map { it[orderKey] }.distinctUntilChanged().map(::decode)

    val sortOptionName = store.data.map { it[sortOptionKey] }.distinctUntilChanged()

    suspend fun setSortOptionName(name: String) {
        store.edit { it[sortOptionKey] = name }
    }

    val gridView = store.data.map { it[gridViewKey] ?: true }.distinctUntilChanged()
    val documentsGridView = store.data.map { it[documentsGridViewKey] ?: true }.distinctUntilChanged()

    suspend fun toggleGridView() {
        store.edit { it[gridViewKey] = !(it[gridViewKey] ?: true) }
    }

    suspend fun toggleDocumentsGridView() {
        store.edit { it[documentsGridViewKey] = !(it[documentsGridViewKey] ?: true) }
    }

    suspend fun reorder(parentId: String?, ids: List<String>) {
        store.edit { prefs ->
            val current = decode(prefs[orderKey])
            val previous = current.find { it.parentId == parentId }
            val now = maxOf(System.currentTimeMillis(), (previous?.updatedAt ?: 0L) + 1)
            val order = FolderOrder(parentId, ids, now)
            prefs[orderKey] = json.encodeToString(mergeFolderOrders(current, listOf(order)))
        }
    }

    suspend fun mergeOrders(remote: List<FolderOrder>): List<FolderOrder> {
        var result = emptyList<FolderOrder>()
        // Read inside edit so a drag during a Drive download cannot be overwritten by a stale snapshot.
        store.edit { prefs ->
            val current = decode(prefs[orderKey])
            result = mergeFolderOrders(current, remote)
            if (result != current) prefs[orderKey] = json.encodeToString(result)
        }
        return result
    }
}
