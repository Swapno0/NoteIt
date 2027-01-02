package com.noteit.app.data.preferences

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.mergeFolderOrders
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.io.IOException

private val Context.libraryStore by preferencesDataStore(
    name = "library",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class SidebarPreferences(val collapsed: Boolean = false, val hidden: Set<String> = emptySet())

// Separate from editor preferences so pen input and tab saves never parse the folder order.
class LibraryPreferences(context: Context) {
    private val store = context.libraryStore
    private val safeData = store.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }
    private val collapsed = booleanPreferencesKey("collapsed")
    private val hidden = stringSetPreferencesKey("hidden")
    private val orderKey = stringPreferencesKey("folder_orders")
    private val sortOptionKey = stringPreferencesKey("sort_option")
    private val gridViewKey = booleanPreferencesKey("grid_view")
    private val documentsGridViewKey = booleanPreferencesKey("documents_grid_view")
    private val json = PageContentSerializer.json

    companion object {
        internal fun decodeFolderOrders(raw: String?): List<FolderOrder> =
            if (raw.isNullOrBlank()) emptyList()
            else runCatching { PageContentSerializer.json.decodeFromString<List<FolderOrder>>(raw) }
                .getOrDefault(emptyList())
    }

    val sidebar = safeData.map {
        SidebarPreferences(it[collapsed] ?: false, it[hidden].orEmpty())
    }.distinctUntilChanged()

    suspend fun toggleSidebar() {
        store.edit { it[collapsed] = !(it[collapsed] ?: false) }
    }

    suspend fun setHidden(items: Set<String>) {
        store.edit { it[hidden] = items }
    }

    val orders = safeData.map { it[orderKey] }.distinctUntilChanged().map(::decodeFolderOrders)

    val sortOptionName = safeData.map { it[sortOptionKey] }.distinctUntilChanged()

    suspend fun setSortOptionName(name: String) {
        store.edit { it[sortOptionKey] = name }
    }

    val gridView = safeData.map { it[gridViewKey] ?: true }.distinctUntilChanged()
    val documentsGridView = safeData.map { it[documentsGridViewKey] ?: true }.distinctUntilChanged()

    suspend fun toggleGridView() {
        store.edit { it[gridViewKey] = !(it[gridViewKey] ?: true) }
    }

    suspend fun toggleDocumentsGridView() {
        store.edit { it[documentsGridViewKey] = !(it[documentsGridViewKey] ?: true) }
    }

    suspend fun reorder(parentId: String?, ids: List<String>) {
        store.edit { prefs ->
            val current = decodeFolderOrders(prefs[orderKey])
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
            val current = decodeFolderOrders(prefs[orderKey])
            result = mergeFolderOrders(current, remote)
            if (result != current) prefs[orderKey] = json.encodeToString(result)
        }
        return result
    }
}
