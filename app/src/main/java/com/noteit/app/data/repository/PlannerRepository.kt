package com.noteit.app.data.repository

import androidx.room.withTransaction
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.data.local.DatabaseRowEntity
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.model.CalendarEventSyncRecord
import com.noteit.app.model.CellValue
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.DatabaseFactory
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseRowSyncRecord
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseStarterTemplate
import com.noteit.app.model.MergedDatabaseResult
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.sync.SyncMetadataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.UUID

data class CalendarWindowBundle(
    val datedRows: List<DatabaseRowEntity>,
    val events: List<CalendarEventEntity>,
    val recurringEvents: List<CalendarEventEntity>
)

class PlannerRepository(
    private val db: NoteItDatabase,
    private val noteRepository: NoteRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val syncMeta: SyncMetadataStore? = null
) {
    private val databaseDao = db.userDatabaseDao()
    private val rowDao = db.databaseRowDao()
    private val eventDao = db.calendarEventDao()

    var onLocalDataChanged: (() -> Unit)? = null

    private fun notifyChanged() {
        onLocalDataChanged?.invoke()
    }

    // region Observe
    fun observeDatabases(): Flow<List<UserDatabaseEntity>> = databaseDao.observeAllActive()
    fun observeDatabase(id: String): Flow<UserDatabaseEntity?> = databaseDao.observeById(id)
    fun observeRows(databaseId: String): Flow<List<DatabaseRowEntity>> = rowDao.observeActiveByDatabase(databaseId)

    fun observeCalendarEntriesInWindow(startEpochDay: Long, endEpochDay: Long): Flow<CalendarWindowBundle> {
        return combine(
            rowDao.observeDatedRowsInWindow(startEpochDay, endEpochDay),
            eventDao.observeInWindow(startEpochDay, endEpochDay),
            eventDao.observeRecurringActive()
        ) { rows, events, recurring ->
            CalendarWindowBundle(
                datedRows = rows,
                events = events,
                recurringEvents = recurring
            )
        }
    }
    // endregion

    // region Databases CRUD
    suspend fun getAllDatabasesIncludingDeleted(): List<UserDatabaseEntity> = databaseDao.getAllIncludingDeleted()
    suspend fun getAllActiveDatabases(): List<UserDatabaseEntity> = databaseDao.getAllActive()
    suspend fun getDatabaseById(id: String): UserDatabaseEntity? = databaseDao.getById(id)
    suspend fun getAllRowsIncludingDeleted(databaseId: String): List<DatabaseRowEntity> =
        rowDao.getAllByDatabaseIncludingDeleted(databaseId)

    suspend fun createDatabase(
        name: String,
        icon: String = "📋",
        colorHex: String = "#4F46E5",
        template: DatabaseStarterTemplate = DatabaseStarterTemplate.BLANK,
        folderId: String? = null
    ): UserDatabaseEntity {
        val now = System.currentTimeMillis()
        val bp = DatabaseFactory.createFromTemplate(
            name = name,
            icon = icon,
            colorHex = colorHex,
            template = template
        )
        val entity = UserDatabaseEntity(
            id = bp.id,
            folderId = folderId,
            name = bp.name,
            icon = bp.icon,
            colorHex = bp.colorHex,
            schemaJson = PlannerSerializer.encodeSchema(bp.schema),
            viewsJson = PlannerSerializer.encodeViews(bp.views),
            showInCalendar = true,
            isDeleted = false,
            syncStatus = SyncStatus.DIRTY.name,
            createdAt = now,
            updatedAt = now,
            lastSyncedAt = 0L
        )
        db.withTransaction {
            databaseDao.upsert(entity)
            syncMeta?.bumpDatabaseMetaUpdatedAt(entity.id, now)
        }
        notifyChanged()
        return entity
    }

    suspend fun moveDatabase(id: String, folderId: String?) {
        val now = System.currentTimeMillis()
        val changed = db.withTransaction {
            if (folderId != null && db.folderDao().getById(folderId)?.isDeleted != false) return@withTransaction false
            databaseDao.moveToFolder(id, folderId, SyncStatus.DIRTY.name, now)
            syncMeta?.bumpDatabaseMetaUpdatedAt(id, now)
            true
        }
        if (changed) notifyChanged()
    }

    suspend fun updateDatabaseAppearance(
        id: String,
        name: String,
        icon: String,
        colorHex: String
    ) {
        val changed = db.withTransaction {
            val existing = databaseDao.getById(id) ?: return@withTransaction false
            val now = System.currentTimeMillis()
            databaseDao.upsert(
                existing.copy(
                    name = name.trim().ifEmpty { existing.name },
                    icon = icon.ifBlank { existing.icon },
                    colorHex = colorHex.ifBlank { existing.colorHex },
                    syncStatus = SyncStatus.DIRTY.name,
                    updatedAt = now
                )
            )
            syncMeta?.bumpDatabaseMetaUpdatedAt(id, now)
            true
        }
        if (changed) notifyChanged()
    }

    suspend fun setDatabaseShowInCalendar(id: String, show: Boolean) {
        val changed = db.withTransaction {
            val existing = databaseDao.getById(id) ?: return@withTransaction false
            if (existing.showInCalendar == show) return@withTransaction false
            val now = System.currentTimeMillis()
            databaseDao.upsert(
                existing.copy(
                    showInCalendar = show,
                    syncStatus = SyncStatus.DIRTY.name,
                    updatedAt = now
                )
            )
            syncMeta?.bumpDatabaseMetaUpdatedAt(id, now)
            true
        }
        if (changed) notifyChanged()
    }

    suspend fun updateSchema(databaseId: String, schema: DatabaseSchema) {
        mutateSchema(databaseId) { schema }
    }

    suspend fun mutateSchema(
        databaseId: String,
        makeVisibleInViewId: String? = null,
        transform: (DatabaseSchema) -> DatabaseSchema
    ) {
        var trashedLinked = false
        val changed = db.withTransaction {
            val existing = databaseDao.getById(databaseId) ?: return@withTransaction false
            val now = System.currentTimeMillis()
            val oldSchema = PlannerSerializer.decodeSchemaStrict(existing.schemaJson)
            val oldPropIds = oldSchema.properties.mapTo(HashSet()) { it.id }
            val oldPropsById = oldSchema.properties.associateBy { it.id }
            val transformed = transform(oldSchema)
            val rawOrderedProps = transformed.properties.mapIndexed { idx, p -> p.copy(sortOrder = idx) }
            val validPropIds = rawOrderedProps.mapTo(HashSet()) { it.id }
            val orderedProps = rawOrderedProps.map { prop ->
                val prev = oldPropsById[prop.id]
                val currentOptIds = prop.options.mapTo(HashSet()) { it.id }
                val removedOptIds = prev?.options.orEmpty()
                    .map { it.id }
                    .filterTo(HashSet()) { it !in currentOptIds }
                val nextDeletedOpts = (prev?.deletedOptionIds.orEmpty() + prop.deletedOptionIds + removedOptIds) - currentOptIds
                val sanitized = prop.copy(deletedOptionIds = nextDeletedOpts)
                if (sanitized.type == PropertyType.DUE_COUNTDOWN &&
                    sanitized.targetDatePropertyId != null &&
                    sanitized.targetDatePropertyId !in validPropIds
                ) {
                    sanitized.copy(targetDatePropertyId = null)
                } else {
                    sanitized
                }
            }
            val addedPropIds = orderedProps.map { it.id }.filter { it !in oldPropIds }
            val oldViews = PlannerSerializer.decodeViewsPayloadStrict(existing.viewsJson)
            val removedPropIds = oldPropIds - validPropIds
            val wasReordered = oldPropIds == validPropIds && oldSchema.properties.map { it.id } != orderedProps.map { it.id }
            val updatedSchema = DatabaseSchema(
                properties = orderedProps,
                deletedPropertyIds = (oldSchema.deletedPropertyIds + removedPropIds) - validPropIds
            )
            val cleanedViews = oldViews.views.map { view ->
                val filteredVisible = view.visiblePropertyIds.filter { it in validPropIds }
                    .ifEmpty { orderedProps.map { it.id } }
                val baseVisible = if (wasReordered) {
                    val visSet = filteredVisible.toHashSet()
                    orderedProps.map { it.id }.filter { it in visSet }
                } else {
                    filteredVisible
                }
                val finalVisible = if (
                    makeVisibleInViewId != null &&
                    view.id == makeVisibleInViewId &&
                    addedPropIds.isNotEmpty()
                ) {
                    (baseVisible + addedPropIds).distinct()
                } else {
                    baseVisible
                }
                view.copy(
                    visiblePropertyIds = finalVisible,
                    filters = view.filters.filter { it.propertyId in validPropIds },
                    sorts = view.sorts.filter { it.propertyId in validPropIds },
                    columnCalculations = view.columnCalculations.filterKeys { it in validPropIds },
                    groupByPropertyId = view.groupByPropertyId?.takeIf { it in validPropIds },
                    subGroupByPropertyId = view.subGroupByPropertyId?.takeIf { it in validPropIds },
                    calendarDatePropertyId = view.calendarDatePropertyId?.takeIf { it in validPropIds }
                )
            }

            // Cascade trash hidden database notebooks attached to removed NOTEBOOK properties.
            val removedNotebookPropIds = oldSchema.properties
                .filter { it.id in removedPropIds && it.type == PropertyType.NOTEBOOK }
                .mapTo(HashSet()) { it.id }
            if (removedNotebookPropIds.isNotEmpty()) {
                val linkedNotebookIds = LinkedHashSet<String>()
                rowDao.getActiveByDatabase(databaseId).forEach { row ->
                    val props = PlannerSerializer.decodePropsStrict(row.propsJson)
                    removedNotebookPropIds.forEach { propId ->
                        props[propId]?.notebookId?.takeIf { it.isNotBlank() }?.let { linkedNotebookIds.add(it) }
                    }
                }
                linkedNotebookIds.forEach { nbId ->
                    if (noteRepository.moveToTrashInTransaction(nbId)) {
                        trashedLinked = true
                    }
                }
            }

            // Re-index primary date fields ONLY when the primary DATE property actually changed.
            val oldPrimaryDatePropId = oldSchema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            val newPrimaryDatePropId = orderedProps.firstOrNull { it.type == PropertyType.DATE }?.id
            val updatedRows = if (oldPrimaryDatePropId != newPrimaryDatePropId) {
                rowDao.getActiveByDatabase(databaseId).mapNotNull { row ->
                    val props = PlannerSerializer.decodePropsStrict(row.propsJson)
                    val dateCell = newPrimaryDatePropId?.let { props[it] }
                    reindexPrimaryDateRow(row, dateCell, now)
                }
            } else {
                emptyList()
            }

            databaseDao.upsert(
                existing.copy(
                    schemaJson = PlannerSerializer.encodeSchema(updatedSchema),
                    viewsJson = PlannerSerializer.encodeViewsPayload(
                        com.noteit.app.model.DatabaseViewsPayload(
                            views = cleanedViews,
                            deletedViewIds = oldViews.deletedViewIds
                        )
                    ),
                    syncStatus = SyncStatus.DIRTY.name,
                    updatedAt = now
                )
            )
            if (updatedRows.isNotEmpty()) {
                rowDao.upsertAll(updatedRows)
            }
            syncMeta?.bumpDatabaseMetaUpdatedAt(databaseId, now)
            true
        }
        if (trashedLinked) noteRepository.onHistoryChanged?.invoke()
        if (changed) notifyChanged()
    }

    suspend fun updateViews(databaseId: String, views: List<SavedDatabaseView>) {
        mutateViews(databaseId) { _, _ -> views }
    }

    suspend fun mutateViews(
        databaseId: String,
        transform: (DatabaseSchema, List<SavedDatabaseView>) -> List<SavedDatabaseView>
    ) {
        val changed = db.withTransaction {
            val existing = databaseDao.getById(databaseId) ?: return@withTransaction false
            val schema = PlannerSerializer.decodeSchemaStrict(existing.schemaJson)
            val currentPayload = PlannerSerializer.decodeViewsPayloadStrict(existing.viewsJson)
            val oldViewIds = currentPayload.views.mapTo(HashSet()) { it.id }
            val nextViews = transform(schema, currentPayload.views)
            val nextViewIds = nextViews.mapTo(HashSet()) { it.id }
            val removedViewIds = oldViewIds - nextViewIds
            val nextDeletedViewIds = (currentPayload.deletedViewIds + removedViewIds) - nextViewIds
            val now = System.currentTimeMillis()
            databaseDao.upsert(
                existing.copy(
                    viewsJson = PlannerSerializer.encodeViewsPayload(
                        com.noteit.app.model.DatabaseViewsPayload(
                            views = nextViews,
                            deletedViewIds = nextDeletedViewIds
                        )
                    ),
                    syncStatus = SyncStatus.DIRTY.name,
                    updatedAt = now
                )
            )
            syncMeta?.bumpDatabaseMetaUpdatedAt(databaseId, now)
            true
        }
        if (changed) notifyChanged()
    }

    suspend fun deleteDatabase(databaseId: String) {
        var trashedLinked = false
        val changed = db.withTransaction {
            val existing = databaseDao.getById(databaseId) ?: return@withTransaction false
            val schema = PlannerSerializer.decodeSchemaStrict(existing.schemaJson)
            val notebookPropIds = schema.properties.filter { it.type == PropertyType.NOTEBOOK }.map { it.id }
            val activeRows = rowDao.getActiveByDatabase(databaseId)
            val linkedNotebookIds = mutableSetOf<String>()
            if (notebookPropIds.isNotEmpty()) {
                activeRows.forEach { row ->
                    val props = PlannerSerializer.decodePropsStrict(row.propsJson)
                    notebookPropIds.forEach { propId ->
                        props[propId]?.notebookId?.takeIf { it.isNotBlank() }?.let { linkedNotebookIds.add(it) }
                    }
                }
            }
            val now = System.currentTimeMillis()
            databaseDao.markDeleted(databaseId, SyncStatus.DIRTY.name, now)
            syncMeta?.bumpDatabaseMetaUpdatedAt(databaseId, now)
            syncMeta?.markDatabasePurged(databaseId)
            linkedNotebookIds.forEach { nbId ->
                if (noteRepository.moveToTrashInTransaction(nbId)) {
                    trashedLinked = true
                }
            }
            true
        }
        if (!changed) return
        if (trashedLinked) noteRepository.onHistoryChanged?.invoke()
        notifyChanged()
    }

    suspend fun hardDeleteDatabaseAndRows(databaseId: String) {
        db.withTransaction {
            rowDao.deleteByDatabaseId(databaseId)
            databaseDao.hardDelete(databaseId)
        }
    }
    // endregion

    // region Rows CRUD
    suspend fun createRow(
        databaseId: String,
        title: String,
        initialProps: Map<String, CellValue> = emptyMap()
    ): DatabaseRowEntity? {
        val row = db.withTransaction {
            val dbEntity = databaseDao.getById(databaseId) ?: return@withTransaction null
            val schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson)
            val primaryDatePropId = schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            val primaryDateCell = primaryDatePropId?.let { initialProps[it] }
            val now = System.currentTimeMillis()
            val nextSort = (rowDao.maxSortOrder(databaseId) ?: -1) + 1
            val created = DatabaseRowEntity(
                id = UUID.randomUUID().toString(),
                databaseId = databaseId,
                title = title.trim().ifEmpty { "Untitled" },
                propsJson = PlannerSerializer.encodeProps(initialProps),
                primaryDateEpochDay = primaryDateCell?.dateEpochDay,
                primaryEndDateEpochDay = primaryDateCell?.endDateEpochDay,
                primaryStartTimeMinutes = primaryDateCell?.startTimeMinutes,
                primaryEndTimeMinutes = primaryDateCell?.endTimeMinutes,
                sortOrder = nextSort,
                isDeleted = false,
                createdAt = now,
                updatedAt = now
            )
            rowDao.upsert(created)
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            created
        } ?: return null
        notifyChanged()
        return row
    }

    suspend fun updateRow(
        databaseId: String,
        rowId: String,
        title: String,
        props: Map<String, CellValue>
    ) {
        var changed = false
        db.withTransaction {
            val existing = rowDao.getById(rowId) ?: return@withTransaction
            val dbEntity = databaseDao.getById(databaseId) ?: return@withTransaction
            val schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson)
            val primaryDatePropId = schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            val primaryDateCell = primaryDatePropId?.let { props[it] }
            val now = System.currentTimeMillis()
            val updated = existing.copy(
                title = title.trim().ifEmpty { "Untitled" },
                propsJson = PlannerSerializer.encodeProps(props),
                primaryDateEpochDay = primaryDateCell?.dateEpochDay,
                primaryEndDateEpochDay = primaryDateCell?.endDateEpochDay,
                primaryStartTimeMinutes = primaryDateCell?.startTimeMinutes,
                primaryEndTimeMinutes = primaryDateCell?.endTimeMinutes,
                updatedAt = now
            )
            rowDao.upsert(updated)
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            changed = true
        }
        if (changed) notifyChanged()
    }

    suspend fun updateRowCell(
        databaseId: String,
        rowId: String,
        property: DatabaseProperty,
        value: CellValue?
    ) {
        var changed = false
        db.withTransaction {
            val existing = rowDao.getById(rowId) ?: return@withTransaction
            val dbEntity = databaseDao.getById(databaseId) ?: return@withTransaction
            val currentProps = PlannerSerializer.decodePropsStrict(existing.propsJson).toMutableMap()
            if (value == null) {
                currentProps.remove(property.id)
            } else {
                currentProps[property.id] = value
            }
            val schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson)
            val primaryDatePropId = schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            val primaryDateCell = primaryDatePropId?.let { currentProps[it] }
            val now = System.currentTimeMillis()
            val updated = existing.copy(
                propsJson = PlannerSerializer.encodeProps(currentProps),
                primaryDateEpochDay = primaryDateCell?.dateEpochDay,
                primaryEndDateEpochDay = primaryDateCell?.endDateEpochDay,
                primaryStartTimeMinutes = primaryDateCell?.startTimeMinutes,
                primaryEndTimeMinutes = primaryDateCell?.endTimeMinutes,
                updatedAt = now
            )
            rowDao.upsert(updated)
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            changed = true
        }
        if (changed) notifyChanged()
    }

    suspend fun deleteRow(databaseId: String, rowId: String) {
        var trashedLinked = false
        val changed = db.withTransaction {
            val existing = rowDao.getById(rowId) ?: return@withTransaction false
            val dbEntity = databaseDao.getById(databaseId)
            val linkedNotebookIds = mutableSetOf<String>()
            if (dbEntity != null) {
                val schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson)
                val props = PlannerSerializer.decodePropsStrict(existing.propsJson)
                schema.properties.filter { it.type == PropertyType.NOTEBOOK }.forEach { prop ->
                    props[prop.id]?.notebookId?.takeIf { it.isNotBlank() }?.let { linkedNotebookIds.add(it) }
                }
            }
            val now = System.currentTimeMillis()
            rowDao.markDeleted(rowId, now)
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            linkedNotebookIds.forEach { nbId ->
                if (noteRepository.moveToTrashInTransaction(nbId)) {
                    trashedLinked = true
                }
            }
            true
        }
        if (!changed) return
        if (trashedLinked) noteRepository.onHistoryChanged?.invoke()
        notifyChanged()
    }

    /**
     * Atomically saves the row edits first and then returns or creates the attached hidden
     * database-owned notebook so Save and Open can never race each other or leak duplicates.
     */
    suspend fun saveRowAndCreateOrGetNotebook(
        databaseId: String,
        rowId: String,
        title: String,
        props: Map<String, CellValue>,
        propertyId: String,
        coverColorHex: String? = null
    ): String? {
        val prefs = preferencesRepository.current()
        val nbId = db.withTransaction {
            val existing = rowDao.getById(rowId) ?: return@withTransaction null
            val dbEntity = databaseDao.getById(databaseId) ?: return@withTransaction null
            val schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson)
            val primaryDatePropId = schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            val primaryDateCell = primaryDatePropId?.let { props[it] }
            val now = System.currentTimeMillis()
            val resolvedTitle = title.trim().ifEmpty { "Untitled" }
            val existingNbId = props[propertyId]?.notebookId
            val validExisting = if (!existingNbId.isNullOrBlank()) {
                noteRepository.getNotebookById(existingNbId)?.takeIf { !it.isDeleted }
            } else null

            val targetNbId = validExisting?.id ?: noteRepository.createNotebookInTransaction(
                title = resolvedTitle.ifEmpty { "Untitled Note" },
                folderId = null,
                coverColorHex = coverColorHex ?: dbEntity.colorHex,
                coverStyle = CoverStyle.MINIMAL,
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex,
                isDatabaseNotebook = true
            ).id

            val finalProps = if (validExisting != null) props else props.toMutableMap().apply {
                put(propertyId, CellValue(notebookId = targetNbId))
            }
            rowDao.upsert(
                existing.copy(
                    title = resolvedTitle,
                    propsJson = PlannerSerializer.encodeProps(finalProps),
                    primaryDateEpochDay = primaryDateCell?.dateEpochDay,
                    primaryEndDateEpochDay = primaryDateCell?.endDateEpochDay,
                    primaryStartTimeMinutes = primaryDateCell?.startTimeMinutes,
                    primaryEndTimeMinutes = primaryDateCell?.endTimeMinutes,
                    updatedAt = now
                )
            )
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            targetNbId
        } ?: return null
        notifyChanged()
        return nbId
    }

    /**
     * Returns the existing valid notebook attached to a Notebook cell, or atomically creates a new
     * hidden database-owned notebook (`isDatabaseNotebook = true`) in a single transaction.
     */
    suspend fun createOrGetNotebookForCell(
        databaseId: String,
        rowId: String,
        propertyId: String,
        defaultTitle: String? = null,
        coverColorHex: String? = null
    ): String? {
        val prefs = preferencesRepository.current()
        var created = false
        val nbId = db.withTransaction {
            val row = rowDao.getById(rowId) ?: return@withTransaction null
            val dbEntity = databaseDao.getById(databaseId) ?: return@withTransaction null
            val props = PlannerSerializer.decodePropsStrict(row.propsJson).toMutableMap()
            val existingNbId = props[propertyId]?.notebookId
            if (!existingNbId.isNullOrBlank()) {
                val existingNb = noteRepository.getNotebookById(existingNbId)
                if (existingNb != null && !existingNb.isDeleted) {
                    return@withTransaction existingNb.id
                }
            }
            val nbTitle = (defaultTitle ?: row.title).trim().ifEmpty { "Untitled Note" }
            val nb = noteRepository.createNotebookInTransaction(
                title = nbTitle,
                folderId = null,
                coverColorHex = coverColorHex ?: dbEntity.colorHex,
                coverStyle = CoverStyle.MINIMAL,
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex,
                isDatabaseNotebook = true
            )
            props[propertyId] = CellValue(notebookId = nb.id)
            val now = System.currentTimeMillis()
            rowDao.upsert(
                row.copy(
                    propsJson = PlannerSerializer.encodeProps(props),
                    updatedAt = now
                )
            )
            databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            created = true
            nb.id
        }
        if (created) notifyChanged()
        return nbId
    }

    suspend fun unlinkNotebookFromCell(databaseId: String, rowId: String, propertyId: String) {
        var trashedLinked = false
        val changed = db.withTransaction {
            val row = rowDao.getById(rowId) ?: return@withTransaction false
            val props = PlannerSerializer.decodePropsStrict(row.propsJson).toMutableMap()
            val nbId = props[propertyId]?.notebookId
            val removed = props.remove(propertyId) != null
            if (removed) {
                val now = System.currentTimeMillis()
                rowDao.upsert(
                    row.copy(
                        propsJson = PlannerSerializer.encodeProps(props),
                        updatedAt = now
                    )
                )
                databaseDao.markDirty(databaseId, SyncStatus.DIRTY.name, now)
            }
            if (!nbId.isNullOrBlank() && noteRepository.moveToTrashInTransaction(nbId)) {
                trashedLinked = true
            }
            removed
        }
        if (trashedLinked) noteRepository.onHistoryChanged?.invoke()
        if (changed) notifyChanged()
    }
    // endregion

    // region Calendar Events CRUD
    suspend fun getAllCalendarEventsIncludingDeleted(): List<CalendarEventEntity> =
        eventDao.getAllIncludingDeleted()

    suspend fun getCalendarEventById(id: String): CalendarEventEntity? = eventDao.getById(id)

    suspend fun createCalendarEvent(
        title: String,
        description: String = "",
        location: String = "",
        colorHex: String = "#4F46E5",
        startDateEpochDay: Long,
        endDateEpochDay: Long = startDateEpochDay,
        startTimeMinutes: Int? = null,
        endTimeMinutes: Int? = null,
        isAllDay: Boolean = true,
        recurrenceRule: RecurrenceRule = RecurrenceRule.NONE,
        linkedNotebookId: String? = null,
        linkedPageIndex: Int? = null
    ): CalendarEventEntity {
        val now = System.currentTimeMillis()
        val safeEnd = maxOf(startDateEpochDay, endDateEpochDay)
        val event = CalendarEventEntity(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifEmpty { "Untitled Event" },
            description = description.trim(),
            location = location.trim(),
            colorHex = colorHex.ifBlank { "#4F46E5" },
            startDateEpochDay = startDateEpochDay,
            endDateEpochDay = safeEnd,
            startTimeMinutes = if (isAllDay) null else startTimeMinutes,
            endTimeMinutes = if (isAllDay) null else endTimeMinutes,
            isAllDay = isAllDay,
            recurrenceRule = com.noteit.app.model.RecurrenceSpec.forNewEvent(recurrenceRule, startDateEpochDay).encode(),
            linkedNotebookId = linkedNotebookId,
            linkedPageIndex = linkedPageIndex,
            isDeleted = false,
            createdAt = now,
            updatedAt = now
        )
        db.withTransaction {
            eventDao.upsert(event)
            syncMeta?.markCalendarDirty()
        }
        notifyChanged()
        return event
    }

    suspend fun updateCalendarEvent(event: CalendarEventEntity) {
        val safeEnd = maxOf(event.startDateEpochDay, event.endDateEpochDay)
        db.withTransaction {
            val now = System.currentTimeMillis()
            val existing = eventDao.getById(event.id)
            val oldSpec = existing?.let { RecurrenceSpec.parse(it.recurrenceRule) }
            val newSpec = RecurrenceSpec.parse(event.recurrenceRule)
            val finalRule = if (existing != null && oldSpec != null && newSpec.isRepeating) {
                val untilChanged = newSpec.untilEpochDay != oldSpec.untilEpochDay || newSpec.rule != oldSpec.rule
                when {
                    untilChanged -> newSpec.copy(
                        untilUpdatedAt = maxOf(now, (oldSpec.untilUpdatedAt ?: 0L) + 1L)
                    ).encode()
                    newSpec.untilUpdatedAt == null && oldSpec.untilUpdatedAt != null ->
                        newSpec.copy(untilUpdatedAt = oldSpec.untilUpdatedAt).encode()
                    else -> event.recurrenceRule
                }
            } else {
                event.recurrenceRule
            }
            eventDao.upsert(
                event.copy(
                    title = event.title.trim().ifEmpty { "Untitled Event" },
                    endDateEpochDay = safeEnd,
                    startTimeMinutes = if (event.isAllDay) null else event.startTimeMinutes,
                    endTimeMinutes = if (event.isAllDay) null else event.endTimeMinutes,
                    recurrenceRule = finalRule,
                    updatedAt = now
                )
            )
            syncMeta?.markCalendarDirty()
        }
        notifyChanged()
    }

    suspend fun deleteCalendarEvent(id: String) {
        db.withTransaction {
            eventDao.markDeleted(id, System.currentTimeMillis())
            syncMeta?.markCalendarDirty()
        }
        notifyChanged()
    }

    suspend fun deleteCalendarEventOccurrence(
        id: String,
        occurrenceStartEpochDay: Long,
        scope: com.noteit.app.model.RecurringDeleteScope
    ) {
        val changed = db.withTransaction {
            val existing = eventDao.getById(id) ?: return@withTransaction false
            val now = System.currentTimeMillis()
            val spec = com.noteit.app.model.RecurrenceSpec.parse(existing.recurrenceRule)
            val updatedSpec = PlannerEngine.applyRecurringDelete(
                startEpochDay = existing.startDateEpochDay,
                endEpochDay = existing.endDateEpochDay,
                spec = spec,
                occurrenceStartEpochDay = occurrenceStartEpochDay,
                scope = scope,
                nowMs = now
            )
            if (updatedSpec == null) {
                eventDao.markDeleted(id, now)
            } else {
                eventDao.upsert(
                    existing.copy(
                        recurrenceRule = updatedSpec.encode(),
                        updatedAt = now
                    )
                )
            }
            syncMeta?.markCalendarDirty()
            true
        }
        if (changed) notifyChanged()
    }
    // endregion

    // region Sync helpers
    suspend fun exportDatabaseBundle(databaseId: String): UserDatabaseExportBundle? {
        val dbEntity = databaseDao.getById(databaseId) ?: return null
        val rows = rowDao.getAllByDatabaseIncludingDeleted(databaseId).map { it.toSyncRecord() }
        val viewsPayload = PlannerSerializer.decodeViewsPayloadStrict(dbEntity.viewsJson)
        return UserDatabaseExportBundle(
            id = dbEntity.id,
            name = dbEntity.name,
            icon = dbEntity.icon,
            colorHex = dbEntity.colorHex,
            folderId = dbEntity.folderId,
            schema = PlannerSerializer.decodeSchemaStrict(dbEntity.schemaJson),
            views = viewsPayload.views,
            showInCalendar = dbEntity.showInCalendar,
            isDeleted = dbEntity.isDeleted,
            createdAt = dbEntity.createdAt,
            updatedAt = dbEntity.updatedAt,
            rows = rows,
            metaUpdatedAt = syncMeta?.getDatabaseMetaUpdatedAt(databaseId),
            deletedViewIds = viewsPayload.deletedViewIds
        )
    }

    suspend fun applyMergedDatabase(
        merged: MergedDatabaseResult,
        driveFileId: String?,
        syncedAt: Long
    ) {
        db.withTransaction {
            val existingDb = databaseDao.getById(merged.id)
            // Guard against overwriting local row edits made while Drive sync was in flight,
            // and keep dirty if any local row was edited newer or added after the sync snapshot.
            val existingRows = rowDao.getAllByDatabaseIncludingDeleted(merged.id).map { it.toSyncRecord() }
            val rowPlan = planDatabaseRowUpsert(existingRows, merged.rows)
            val rowsToUpsert = rowPlan.rowsToUpsert.map { it.toEntity() }
            val hasNewerLocalRow = rowPlan.hasNewerOrAddedLocalRow
            val localMetaTs = syncMeta?.getDatabaseMetaUpdatedAt(merged.id)
            val keepLocalDbMeta = existingDb != null && (
                (localMetaTs != null && merged.metaUpdatedAt != null && localMetaTs > merged.metaUpdatedAt) ||
                    (localMetaTs != null && merged.metaUpdatedAt == null) ||
                    (localMetaTs == null && merged.metaUpdatedAt == null && existingDb.updatedAt > merged.updatedAt)
                )
            val preserveDirty = keepLocalDbMeta || hasNewerLocalRow

            val nextDbEntity = if (keepLocalDbMeta && existingDb != null) {
                existingDb.copy(
                    driveFileId = driveFileId ?: existingDb.driveFileId,
                    syncStatus = SyncStatus.DIRTY.name
                )
            } else {
                UserDatabaseEntity(
                    id = merged.id,
                    name = merged.name,
                    icon = merged.icon,
                    colorHex = merged.colorHex,
                    folderId = merged.folderId,
                    schemaJson = PlannerSerializer.encodeSchema(merged.schema),
                    viewsJson = PlannerSerializer.encodeViewsPayload(
                        com.noteit.app.model.DatabaseViewsPayload(
                            views = merged.views,
                            deletedViewIds = merged.deletedViewIds
                        )
                    ),
                    showInCalendar = merged.showInCalendar,
                    isDeleted = merged.isDeleted,
                    driveFileId = driveFileId,
                    syncStatus = if (preserveDirty) SyncStatus.DIRTY.name else SyncStatus.SYNCED.name,
                    createdAt = merged.createdAt,
                    updatedAt = merged.updatedAt,
                    lastSyncedAt = syncedAt
                )
            }
            databaseDao.upsert(nextDbEntity)
            if (rowsToUpsert.isNotEmpty()) {
                rowDao.upsertAll(rowsToUpsert)
            }
            if (!keepLocalDbMeta && merged.metaUpdatedAt != null) {
                syncMeta?.setDatabaseMetaUpdatedAt(
                    merged.id,
                    maxOf(localMetaTs ?: 0L, merged.metaUpdatedAt)
                )
            }
        }
    }

    suspend fun updateDatabaseSyncMetadata(
        id: String,
        driveFileId: String?,
        syncStatus: SyncStatus,
        lastSyncedAt: Long
    ) {
        databaseDao.updateSyncMetadata(id, driveFileId, syncStatus.name, lastSyncedAt)
    }

    suspend fun clearSyncBindings() {
        databaseDao.clearSyncBindings()
    }

    suspend fun upsertSyncedCalendarEvents(records: List<CalendarEventSyncRecord>): Boolean {
        if (records.isEmpty()) return false
        return db.withTransaction {
            val existing = eventDao.getAllIncludingDeleted().map { it.toSyncRecord() }
            val plan = planCalendarSyncUpsert(existing, records)
            if (plan.eventsToUpsert.isNotEmpty()) {
                eventDao.upsertAll(plan.eventsToUpsert.map { it.toEntity() })
            }
            plan.hasNewerOrAddedLocalEvents
        }
    }

    fun DatabaseRowEntity.toSyncRecord() = DatabaseRowSyncRecord(
        id = id,
        databaseId = databaseId,
        title = title,
        propsJson = propsJson,
        primaryDateEpochDay = primaryDateEpochDay,
        primaryEndDateEpochDay = primaryEndDateEpochDay,
        primaryStartTimeMinutes = primaryStartTimeMinutes,
        primaryEndTimeMinutes = primaryEndTimeMinutes,
        sortOrder = sortOrder,
        isDeleted = isDeleted,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    fun DatabaseRowSyncRecord.toEntity() = DatabaseRowEntity(
        id = id,
        databaseId = databaseId,
        title = title,
        propsJson = propsJson,
        primaryDateEpochDay = primaryDateEpochDay,
        primaryEndDateEpochDay = primaryEndDateEpochDay,
        primaryStartTimeMinutes = primaryStartTimeMinutes,
        primaryEndTimeMinutes = primaryEndTimeMinutes,
        sortOrder = sortOrder,
        isDeleted = isDeleted,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    fun CalendarEventEntity.toSyncRecord() = CalendarEventSyncRecord(
        id = id,
        title = title,
        description = description,
        location = location,
        colorHex = colorHex,
        startDateEpochDay = startDateEpochDay,
        endDateEpochDay = endDateEpochDay,
        startTimeMinutes = startTimeMinutes,
        endTimeMinutes = endTimeMinutes,
        isAllDay = isAllDay,
        recurrenceRule = recurrenceRule,
        linkedNotebookId = linkedNotebookId,
        linkedPageIndex = linkedPageIndex,
        isDeleted = isDeleted,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    fun CalendarEventSyncRecord.toEntity() = CalendarEventEntity(
        id = id,
        title = title,
        description = description,
        location = location,
        colorHex = colorHex,
        startDateEpochDay = startDateEpochDay,
        endDateEpochDay = endDateEpochDay,
        startTimeMinutes = startTimeMinutes,
        endTimeMinutes = endTimeMinutes,
        isAllDay = isAllDay,
        recurrenceRule = recurrenceRule,
        linkedNotebookId = linkedNotebookId,
        linkedPageIndex = linkedPageIndex,
        isDeleted = isDeleted,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
    // endregion

    internal data class DatabaseRowUpsertPlan(
        val rowsToUpsert: List<DatabaseRowSyncRecord>,
        val hasNewerOrAddedLocalRow: Boolean
    )

    internal data class CalendarUpsertPlan(
        val eventsToUpsert: List<CalendarEventSyncRecord>,
        val hasNewerOrAddedLocalEvents: Boolean
    )

    companion object {
        internal fun reindexPrimaryDateRow(
            row: DatabaseRowEntity,
            dateCell: CellValue?,
            now: Long
        ): DatabaseRowEntity? {
            val nextStart = dateCell?.dateEpochDay
            val nextEnd = dateCell?.endDateEpochDay
            val nextStartMin = dateCell?.startTimeMinutes
            val nextEndMin = dateCell?.endTimeMinutes
            if (row.primaryDateEpochDay == nextStart &&
                row.primaryEndDateEpochDay == nextEnd &&
                row.primaryStartTimeMinutes == nextStartMin &&
                row.primaryEndTimeMinutes == nextEndMin
            ) {
                return null
            }
            return row.copy(
                primaryDateEpochDay = nextStart,
                primaryEndDateEpochDay = nextEnd,
                primaryStartTimeMinutes = nextStartMin,
                primaryEndTimeMinutes = nextEndMin,
                updatedAt = maxOf(now, row.updatedAt + 1L)
            )
        }

        internal fun planDatabaseRowUpsert(
            existingLocalRows: List<DatabaseRowSyncRecord>,
            mergedIncomingRows: List<DatabaseRowSyncRecord>
        ): DatabaseRowUpsertPlan {
            val existingById = existingLocalRows.associateBy { it.id }
            val incomingIds = mergedIncomingRows.mapTo(HashSet(mergedIncomingRows.size)) { it.id }
            val rowsToUpsert = mergedIncomingRows.filter { incoming ->
                val local = existingById[incoming.id]
                local == null || local.updatedAt <= incoming.updatedAt
            }
            val hasNewerExisting = mergedIncomingRows.any { incoming ->
                val local = existingById[incoming.id]
                local != null && local.updatedAt > incoming.updatedAt
            }
            val hasAddedLocal = existingById.keys.any { it !in incomingIds }
            return DatabaseRowUpsertPlan(
                rowsToUpsert = rowsToUpsert,
                hasNewerOrAddedLocalRow = hasNewerExisting || hasAddedLocal
            )
        }

        internal fun planCalendarSyncUpsert(
            existingLocal: List<CalendarEventSyncRecord>,
            mergedIncoming: List<CalendarEventSyncRecord>
        ): CalendarUpsertPlan {
            val existingById = existingLocal.associateBy { it.id }
            val incomingIds = mergedIncoming.mapTo(HashSet(mergedIncoming.size)) { it.id }
            val eventsToUpsert = mergedIncoming.filter { incoming ->
                val local = existingById[incoming.id]
                local == null || local.updatedAt <= incoming.updatedAt
            }
            val hasNewerExisting = mergedIncoming.any { incoming ->
                val local = existingById[incoming.id]
                local != null && local.updatedAt > incoming.updatedAt
            }
            val hasAddedLocal = existingById.keys.any { it !in incomingIds }
            return CalendarUpsertPlan(
                eventsToUpsert = eventsToUpsert,
                hasNewerOrAddedLocalEvents = hasNewerExisting || hasAddedLocal
            )
        }
    }
}
