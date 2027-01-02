package com.noteit.app.documents

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Pure JVM-testable undo/redo-safe merge rules for incoming focused Drive sync documents. */
object DocumentSyncUndoLogic {
    const val MAX_HISTORY_SNAPSHOTS = 15
    const val MAX_HISTORY_CHARS = 250_000

    fun shouldApplyRemote(
        current: TextDocument?,
        remote: TextDocument,
        hasPendingLocalEdits: Boolean
    ): Boolean {
        if (current == null || current.id != remote.id || remote.deleted) return false
        if (hasPendingLocalEdits) return false
        if (current.sameContentAs(remote)) return false
        return true
    }

    fun shouldRefreshRevisionOnly(
        current: TextDocument?,
        disk: TextDocument,
        hasPendingLocalEdits: Boolean
    ): Boolean {
        if (current == null || current.id != disk.id || disk.deleted) return false
        if (hasPendingLocalEdits) return false
        return current.sameContentAs(disk) && current.revision != disk.revision
    }

    fun shouldEnqueueSaveOnLeave(
        hasDocument: Boolean,
        hasPendingLocalEdits: Boolean,
        dirtyGeneration: Long,
        lastSavedGeneration: Long,
        lastEnqueuedSaveGeneration: Long
    ): Boolean = hasDocument && hasPendingLocalEdits &&
        dirtyGeneration > maxOf(lastSavedGeneration, lastEnqueuedSaveGeneration)

    fun trimHistory(history: ArrayDeque<TextDocument>) {
        while (history.size > MAX_HISTORY_SNAPSHOTS || (history.size > 1 && history.sumOf { d ->
                d.blocks.sumOf { it.text.length + it.columns.sumOf { c -> c.length } }
            } > MAX_HISTORY_CHARS)
        ) {
            history.removeFirst()
        }
    }

    fun applyRemote(
        current: TextDocument,
        remote: TextDocument,
        history: ArrayDeque<TextDocument>,
        redo: ArrayDeque<TextDocument>
    ): TextDocument {
        history.addLast(current)
        trimHistory(history)
        redo.clear()
        val normalizedBlocks = TextEditing.ensureTrailingEditableBlock(remote.blocks)
        return if (normalizedBlocks === remote.blocks) remote else remote.copy(blocks = normalizedBlocks)
    }
}

class DocumentViewModel(private val context: Context, val store: DocumentStore) : ViewModel() {
    var document by mutableStateOf<TextDocument?>(null); private set
    var error by mutableStateOf<String?>(null)
    var focusId by mutableStateOf<String?>(null)
    var recordingId by mutableStateOf<String?>(null); private set
    var playingId by mutableStateOf<String?>(null); private set
    var scrollIndex = 0
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var recordingName: String? = null
    private var activeRecordingTemp: File? = null
    private var recordingStarted = 0L
    private var audioStartJob: Job? = null
    private var playJob: Job? = null
    private val audioCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null
    private var loadJob: Job? = null
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var dirtyGeneration by mutableLongStateOf(0L); private set
    @Volatile var lastSavedGeneration: Long = 0L; private set
    @Volatile private var lastEnqueuedSaveGeneration: Long = 0L
    var onLocalEdit: (() -> Unit)? = null
    var onAudioWillStart: (() -> Unit)? = null
    private val history = ArrayDeque<TextDocument>()
    private val redo = ArrayDeque<TextDocument>()
    private fun syncUndoFlags() {
        canUndo = history.isNotEmpty()
        canRedo = redo.isNotEmpty()
    }
    fun hasPendingLocalEdits(): Boolean = saveJob?.isActive == true || dirtyGeneration > lastSavedGeneration
    private var historyAt = 0L
    private var lastHistoryKey: String? = null
    private var resumeId: String? = null
    private val positions = mutableMapOf<String, Pair<Int, String?>>()

    fun open(id: String) {
        if (id == document?.id) return
        leave()
        loadJob?.cancel()
        document = null
        dirtyGeneration = 0L
        lastSavedGeneration = 0L
        lastEnqueuedSaveGeneration = 0L
        lastHistoryKey = null
        history.clear(); redo.clear(); syncUndoFlags()
        loadJob = viewModelScope.launch {
            try {
                store.flushPendingSaves()
                val loaded = store.load(id)
                ensureActive()
                if (loaded.deleted) {
                    return@launch
                }
                val normalizedBlocks = TextEditing.ensureTrailingEditableBlock(loaded.blocks)
                document = if (normalizedBlocks === loaded.blocks) loaded else loaded.copy(blocks = normalizedBlocks)
                scrollIndex = positions[id]?.first ?: store.syncPrefs.getInt("scroll-$id", 0)
                focusId = positions[id]?.second ?: store.syncPrefs.getString("focus-$id", null)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = "Cannot open note: ${e.message}" }
        }
    }
    fun create(folderId: String? = null, onCreated: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            try {
                val doc = store.createDocument(folderId)
                if (onCreated != null) onCreated(doc.id) else open(doc.id)
            } catch (e: Exception) {
                error = "Cannot create note: ${e.message}"
            }
        }
    }
    fun showLibrary() {
        leave(); loadJob?.cancel(); document = null; dirtyGeneration = 0L; lastSavedGeneration = 0L; lastEnqueuedSaveGeneration = 0L; lastHistoryKey = null; history.clear(); redo.clear(); syncUndoFlags()
    }
    fun background() { resumeId = document?.id; showLibrary() }
    fun foreground() { resumeId?.let { resumeId = null; open(it) } }
    fun change(coalesceKey: String? = null, transform: (TextDocument) -> TextDocument) {
        val old = document ?: return
        val next = transform(old)
        val normalizedBlocks = TextEditing.ensureTrailingEditableBlock(next.blocks)
        val normalized = if (normalizedBlocks === next.blocks) next else next.copy(blocks = normalizedBlocks)
        if (normalized == old) return
        val now = android.os.SystemClock.elapsedRealtime()
        val shouldCoalesce = coalesceKey != null && coalesceKey == lastHistoryKey && (now - historyAt <= 800)
        if (!shouldCoalesce) {
            history.addLast(old)
            DocumentSyncUndoLogic.trimHistory(history)
            historyAt = now
            lastHistoryKey = coalesceKey
        }
        redo.clear()
        syncUndoFlags()
        dirtyGeneration++
        onLocalEdit?.invoke()
        document = normalized.copy(revision = UUID.randomUUID().toString(), updatedAt = System.currentTimeMillis())
        scheduleSave()
    }
    /** Updates an open document's folderId from an external move/folder deletion and persists immediately. */
    suspend fun applyExternalFolderChange(newFolderId: String?, expectedOldFolderId: String? = null): Boolean {
        val cur = document ?: return false
        if (expectedOldFolderId != null && cur.folderId != expectedOldFolderId) return false
        if (cur.folderId == newFolderId) return false
        saveJob?.cancel()
        val updated = cur.copy(
            folderId = newFolderId,
            revision = UUID.randomUUID().toString(),
            updatedAt = System.currentTimeMillis()
        )
        dirtyGeneration++
        val gen = dirtyGeneration
        lastEnqueuedSaveGeneration = gen
        document = updated
        store.save(updated, notify = false)
        lastSavedGeneration = maxOf(lastSavedGeneration, gen)
        return true
    }
    private fun scheduleSave() {
        saveJob?.cancel()
        val gen = dirtyGeneration
        saveJob = viewModelScope.launch {
            delay(600)
            val snap = document ?: return@launch
            if (gen <= maxOf(lastSavedGeneration, lastEnqueuedSaveGeneration)) return@launch
            lastEnqueuedSaveGeneration = gen
            store.enqueueSave(snap) {
                lastSavedGeneration = maxOf(lastSavedGeneration, gen)
            }
        }
    }
    fun applySyncedDocument(remote: TextDocument): Boolean {
        val current = document ?: return false
        if (DocumentSyncUndoLogic.shouldRefreshRevisionOnly(current, remote, hasPendingLocalEdits())) {
            document = current.copy(revision = remote.revision, updatedAt = remote.updatedAt)
            return true
        }
        if (!DocumentSyncUndoLogic.shouldApplyRemote(current, remote, hasPendingLocalEdits())) return false
        document = DocumentSyncUndoLogic.applyRemote(current, remote, history, redo)
        syncUndoFlags()
        return true
    }
    /**
     * Checks disk on foreground resume after background sync may have updated or purged the open document.
     * Returns false when the document was deleted/trashed on disk so the workspace can close its pane.
     */
    suspend fun reloadFromDiskIfUpdated(): Boolean {
        val current = document ?: return true
        if (hasPendingLocalEdits()) return true
        val disk = try {
            store.flushPendingSaves()
            if (!store.file(current.id).exists()) null else store.load(current.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return true
        }
        if (disk == null || disk.deleted) return false
        if (document?.id == current.id && !hasPendingLocalEdits()) {
            applySyncedDocument(disk)
        }
        return true
    }
    fun update(id: String, transform: (TextBlock) -> TextBlock) = change { d -> d.copy(blocks = d.blocks.map { if (it.id == id) transform(it) else it }) }
    fun add(kind: TextBlockKind = TextBlockKind.TEXT, after: String? = focusId): String {
        val colCount = TextEditing.columnCount(kind)
        val b = if (colCount > 0) TextBlock(
            kind = kind,
            columns = List(colCount) { "" },
            columnWeights = TextEditing.defaultColumnWeights(colCount)
        ) else TextBlock(kind = kind)
        change { d ->
            val index = d.blocks.indexOfFirst { it.id == after }.takeIf { it >= 0 } ?: d.blocks.lastIndex
            d.copy(blocks = d.blocks.toMutableList().apply { add(index + 1, b) })
        }
        focusId = b.id
        return b.id
    }
    fun updateRichText(id: String, text: String, spans: List<InlineSpan>) =
        change(coalesceKey = "text-$id") { d -> d.copy(blocks = d.blocks.map { if (it.id == id) it.copy(text = text, spans = spans) else it }) }
    fun updateSpans(id: String, spans: List<InlineSpan>) =
        update(id) { it.copy(spans = spans) }
    fun updateColumnText(id: String, columnIndex: Int, text: String) {
        change(coalesceKey = "col-$id-$columnIndex") { d ->
            d.copy(blocks = d.blocks.map { block ->
                if (block.id != id) block
                else {
                    val count = TextEditing.columnCount(block.kind)
                    if (count <= 0 || columnIndex !in 0 until count) block
                    else {
                        val cols = TextEditing.normalizeColumnTexts(block.columns, count).toMutableList()
                        cols[columnIndex] = text
                        block.copy(columns = cols)
                    }
                }
            })
        }
    }
    fun updateColumnRichText(id: String, columnIndex: Int, text: String, spans: List<InlineSpan>) {
        change(coalesceKey = "col-$id-$columnIndex") { d ->
            d.copy(blocks = d.blocks.map { block ->
                if (block.id != id) block
                else {
                    val count = TextEditing.columnCount(block.kind)
                    if (count <= 0 || columnIndex !in 0 until count) block
                    else {
                        val cols = TextEditing.normalizeColumnTexts(block.columns, count).toMutableList()
                        val colSpans = List(count) { idx -> block.columnSpans.getOrElse(idx) { emptyList() } }.toMutableList()
                        cols[columnIndex] = text
                        colSpans[columnIndex] = spans
                        block.copy(columns = cols, columnSpans = colSpans)
                    }
                }
            })
        }
    }
    fun updateColumnSpans(id: String, columnIndex: Int, spans: List<InlineSpan>) {
        update(id) { block ->
            val count = TextEditing.columnCount(block.kind)
            if (count <= 0 || columnIndex !in 0 until count) block
            else {
                val colSpans = List(count) { idx -> block.columnSpans.getOrElse(idx) { emptyList() } }.toMutableList()
                colSpans[columnIndex] = spans
                block.copy(columnSpans = colSpans)
            }
        }
    }
    fun updateColumnWeights(id: String, weights: List<Float>) {
        update(id) { block ->
            val count = TextEditing.columnCount(block.kind)
            if (count <= 0) block
            else block.copy(columnWeights = TextEditing.normalizeColumnWeights(weights, count))
        }
    }
    fun split(id: String, before: String, after: String) {
        val doc = document ?: return
        val index = doc.blocks.indexOfFirst { it.id == id }; if (index < 0) return
        val b = doc.blocks[index]
        if (before.isEmpty() && after.isEmpty() && b.kind in listOf(TextBlockKind.BULLET, TextBlockKind.NUMBER, TextBlockKind.TODO)) {
            update(id) { it.copy(kind = TextBlockKind.TEXT, depth = 0) }; return
        }
        val kind = if (b.kind in listOf(TextBlockKind.BULLET, TextBlockKind.NUMBER, TextBlockKind.TODO)) b.kind else TextBlockKind.TEXT
        val (beforeSpans, afterSpans) = RichText.split(b.spans, before.length, after.length)
        val next = TextBlock(
            kind = kind,
            text = after,
            depth = (b.depth + if (b.kind == TextBlockKind.TOGGLE) 1 else 0).coerceAtMost(6),
            textColor = b.textColor,
            spans = afterSpans
        )
        change {
            it.copy(
                blocks = it.blocks.toMutableList().apply {
                    set(
                        index,
                        b.copy(
                            text = before,
                            spans = beforeSpans,
                            collapsed = if (b.kind == TextBlockKind.TOGGLE) false else b.collapsed
                        )
                    )
                    add(index + 1, next)
                }
            )
        }
        focusId = next.id
    }
    fun deleteDocument(id: String) {
        if (id == document?.id) {
            leave()
            loadJob?.cancel()
            document = null
            history.clear()
            redo.clear()
            syncUndoFlags()
        }
        viewModelScope.launch {
            try {
                store.flushPendingSaves()
                store.deleteDocument(id)
            } catch (e: Exception) {
                error = "Cannot delete note: ${e.message}"
            }
        }
    }
    fun continueWriting() {
        val doc = document ?: return
        val last = doc.blocks.lastOrNull()
        if (last != null && TextEditing.isContinuousTextKind(last.kind)) {
            focusId = last.id
        } else {
            add(kind = TextBlockKind.TEXT, after = last?.id)
        }
    }
    fun remove(id: String) {
        if (id == recordingId) stopRecording()
        if (id == playingId) stopPlayback()
        val old = document ?: return
        val visible = TextEditing.visible(old.blocks)
        val idx = visible.indexOfFirst { it.id == id }
        val last = old.blocks.lastOrNull()
        val prev = old.blocks.getOrNull(old.blocks.lastIndex - 1)
        if (last != null &&
            last.id == id &&
            TextEditing.isTrailingBlankTextBlock(last) &&
            (prev == null || !TextEditing.isTrailingBlankTextBlock(prev))
        ) {
            focusId = visible.getOrNull(idx - 1)?.id ?: id
            return
        }
        change { d -> d.copy(blocks = d.blocks.filterNot { it.id == id }.ifEmpty { listOf(TextBlock()) }) }
        focusId = visible.getOrNull(idx - 1)?.id
            ?: visible.getOrNull(idx + 1)?.id
            ?: document?.blocks?.firstOrNull()?.id
    }
    fun ensureEditableAfter(id: String) {
        val doc = document ?: return
        val index = doc.blocks.indexOfFirst { it.id == id }
        if (index < 0) return
        val next = doc.blocks.getOrNull(index + 1)
        if (next == null || next.kind == TextBlockKind.DIVIDER || next.kind == TextBlockKind.TOC) {
            val created = TextBlock(kind = TextBlockKind.TEXT)
            change { d -> d.copy(blocks = d.blocks.toMutableList().apply { add(index + 1, created) }) }
            focusId = created.id
        } else {
            focusId = next.id
        }
    }
    fun indent(id: String, out: Boolean) = change { it.copy(blocks = TextEditing.indent(it.blocks, id, out)) }
    fun indentMultiple(ids: List<String>, out: Boolean) = change { doc ->
        doc.copy(blocks = TextEditing.indentMultiple(doc.blocks, ids, out))
    }
    fun updateProperties(properties: List<DocumentProperty>) = change { doc ->
        DocumentPropertiesLogic.withProperties(doc, properties)
    }
    fun addProperty(property: DocumentProperty) = change { doc ->
        DocumentPropertiesLogic.withProperties(doc, doc.properties + property)
    }
    fun updateProperty(propId: String, transform: (DocumentProperty) -> DocumentProperty) = change { doc ->
        val updated = doc.properties.map { if (it.id == propId) transform(it) else it }
        DocumentPropertiesLogic.withProperties(doc, updated)
    }
    fun removeProperty(propId: String) = change { doc ->
        DocumentPropertiesLogic.withProperties(doc, doc.properties.filterNot { it.id == propId })
    }
    fun replaceRun(oldRunBlocks: List<TextBlock>, newRunBlocks: List<TextBlock>) = change(coalesceKey = "run") { doc ->
        doc.copy(blocks = ContinuousRunCodec.replaceRunBlocks(doc.blocks, oldRunBlocks, newRunBlocks))
    }
    fun replaceBlocks(blocks: List<TextBlock>) = change { doc ->
        doc.copy(blocks = blocks)
    }
    fun undo(forward: Boolean = false) {
        val from = if (forward) redo else history; val to = if (forward) history else redo
        if (from.isEmpty()) return
        document?.let {
            to.addLast(it)
            DocumentSyncUndoLogic.trimHistory(to)
        }
        val restored = from.removeLast()
        lastHistoryKey = null
        val normalizedBlocks = TextEditing.ensureTrailingEditableBlock(restored.blocks)
        dirtyGeneration++
        onLocalEdit?.invoke()
        document = restored.copy(
            blocks = normalizedBlocks,
            revision = UUID.randomUUID().toString(),
            updatedAt = System.currentTimeMillis()
        )
        syncUndoFlags()
        scheduleSave()
    }
    fun pdf(uri: Uri, targetDocId: String, blockId: String) {
        viewModelScope.launch {
            loadJob?.join()
            if (document == null && resumeId == targetDocId) {
                open(targetDocId)
                loadJob?.join()
            }
            try {
                val displayName = store.queryDisplayName(uri).orEmpty()
                val (name, pageCount) = store.importPdf(uri)
                if (document?.id == targetDocId && document?.blocks?.any { it.id == blockId } == true) {
                    update(blockId) {
                        it.copy(
                            kind = TextBlockKind.PDF,
                            attachment = name,
                            pdfPageCount = pageCount,
                            text = it.text.ifBlank { displayName.removeSuffix(".pdf").removeSuffix(".PDF") }
                        )
                    }
                } else {
                    withContext(Dispatchers.IO) { store.attachment(name).delete() }
                    error = "PDF insertion was canceled because the note changed."
                }
            } catch (e: Exception) {
                error = "Could not insert PDF: ${e.message}"
            }
        }
    }
    fun importAudio(uri: Uri, targetDocId: String, blockId: String) {
        viewModelScope.launch {
            loadJob?.join()
            if (document == null && resumeId == targetDocId) {
                open(targetDocId)
                loadJob?.join()
            }
            try {
                val displayName = store.queryDisplayName(uri).orEmpty()
                val (name, durationMs) = store.importAudio(uri)
                if (document?.id == targetDocId && document?.blocks?.any { it.id == blockId } == true) {
                    update(blockId) {
                        it.copy(
                            kind = TextBlockKind.AUDIO,
                            attachment = name,
                            durationMs = durationMs,
                            text = it.text.ifBlank { displayName }
                        )
                    }
                } else {
                    withContext(Dispatchers.IO) { store.attachment(name).delete() }
                    error = "Audio import was canceled because the note changed."
                }
            } catch (e: Exception) {
                error = "Could not import audio: ${e.message}"
            }
        }
    }
    fun image(uri: Uri, targetDocId: String, blockId: String) {
        viewModelScope.launch {
            loadJob?.join()
            if (document == null && resumeId == targetDocId) {
                open(targetDocId)
                loadJob?.join()
            }
            try {
                val name = store.importImage(uri)
                if (document?.id == targetDocId && document?.blocks?.any { it.id == blockId } == true) {
                    update(blockId) { it.copy(kind = TextBlockKind.IMAGE, attachment = name) }
                } else {
                    withContext(Dispatchers.IO) { store.attachment(name).delete() }
                    error = "Image insertion was canceled because the note changed."
                }
            } catch (e: Exception) {
                error = "Could not insert image: ${e.message}"
            }
        }
    }
    fun record(id: String, expectedDocId: String? = null) {
        if (loadJob?.isActive == true) {
            viewModelScope.launch {
                loadJob?.join()
                startRecordingNow(id, expectedDocId)
            }
        } else {
            startRecordingNow(id, expectedDocId)
        }
    }
    @Suppress("DEPRECATION")
    private fun startRecordingNow(id: String, expectedDocId: String?) {
        val targetDocId = expectedDocId ?: document?.id ?: return
        if (recordingId != null ||
            audioStartJob?.isActive == true ||
            document?.id != targetDocId ||
            document?.blocks?.none { it.id == id } != false
        ) return
        onAudioWillStart?.invoke()
        stopPlayback()
        val name = "${UUID.randomUUID()}.m4a"
        val dest = store.attachment(name)
        val temp = File(dest.absolutePath + ".recording")
        recordingId = id
        recordingName = name
        activeRecordingTemp = temp
        audioStartJob = viewModelScope.launch {
            var created: MediaRecorder? = null
            try {
                val startedRecorder = withContext(Dispatchers.IO) {
                    val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
                    created = r
                    r.setAudioSource(MediaRecorder.AudioSource.MIC)
                    r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    r.setAudioEncodingBitRate(64_000)
                    r.setAudioSamplingRate(44_100)
                    r.setAudioChannels(1)
                    r.setOutputFile(temp.absolutePath)
                    r.prepare()
                    r.start()
                    r
                }
                if (recordingId != id || recordingName != name ||
                    document?.id != targetDocId || document?.blocks?.none { it.id == id } != false
                ) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { startedRecorder.stop() }
                        runCatching { startedRecorder.release() }
                        temp.delete()
                    }
                    if (recordingName == name) {
                        recordingId = null
                        recordingName = null
                        activeRecordingTemp = null
                    }
                    return@launch
                }
                recorder = startedRecorder
                recordingStarted = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) {
                val toRelease = created
                withContext(NonCancellable + Dispatchers.IO) {
                    if (toRelease != null) runCatching { toRelease.release() }
                    temp.delete()
                }
                if (recordingName == name) {
                    recordingId = null
                    recordingName = null
                    activeRecordingTemp = null
                }
                throw e
            } catch (e: Exception) {
                val toRelease = created
                withContext(NonCancellable + Dispatchers.IO) {
                    if (toRelease != null) runCatching { toRelease.release() }
                    temp.delete()
                }
                if (recordingName == name) {
                    recordingId = null
                    recordingName = null
                    activeRecordingTemp = null
                }
                error = "Recording could not start: ${e.message}"
            } finally {
                audioStartJob = null
            }
        }
    }
    fun stopRecording(forLeaveDocSnapshot: TextDocument? = null) {
        audioStartJob?.cancel()
        audioStartJob = null
        val r = recorder
        val id = recordingId
        val name = recordingName
        val temp = activeRecordingTemp
        val started = recordingStarted
        recorder = null
        recordingId = null
        recordingName = null
        activeRecordingTemp = null
        if (r == null || name == null) {
            if (temp != null) {
                audioCleanupScope.launch { runCatching { temp.delete() } }
            }
            return
        }
        val duration = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
        val dest = store.attachment(name)
        val tempFile = temp ?: File(dest.absolutePath + ".recording")
        val targetDocId = forLeaveDocSnapshot?.id ?: document?.id
        audioCleanupScope.launch {
            var finalized = false
            var failureMessage: String? = null
            try {
                r.stop()
                check(tempFile.renameTo(dest)) { "Could not finalize audio" }
                finalized = true
            } catch (e: Exception) {
                runCatching { tempFile.delete() }
                runCatching { if (dest.exists() && dest.length() == 0L) dest.delete() }
                failureMessage = e.message
            } finally {
                runCatching { r.release() }
            }
            if (!finalized) {
                if (forLeaveDocSnapshot == null) {
                    withContext(Dispatchers.Main.immediate) {
                        error = "Recording was too short or could not be saved: $failureMessage"
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main.immediate) {
                val stillOpenAndHasBlock = id != null &&
                    document?.id == targetDocId &&
                    document?.blocks?.any { it.id == id } == true
                when {
                    forLeaveDocSnapshot != null && id != null && forLeaveDocSnapshot.blocks.any { it.id == id } -> {
                        val updatedDoc = forLeaveDocSnapshot.copy(
                            blocks = forLeaveDocSnapshot.blocks.map {
                                if (it.id == id) it.copy(kind = TextBlockKind.AUDIO, attachment = name, durationMs = duration) else it
                            },
                            revision = UUID.randomUUID().toString(),
                            updatedAt = System.currentTimeMillis()
                        )
                        if (stillOpenAndHasBlock) {
                            dirtyGeneration++
                            val gen = dirtyGeneration
                            lastEnqueuedSaveGeneration = gen
                            document = updatedDoc
                            store.enqueueSave(updatedDoc) {
                                lastSavedGeneration = maxOf(lastSavedGeneration, gen)
                            }
                        } else {
                            store.enqueueSave(updatedDoc)
                        }
                    }
                    stillOpenAndHasBlock -> {
                        update(id!!) { it.copy(kind = TextBlockKind.AUDIO, attachment = name, durationMs = duration) }
                    }
                    else -> {
                        withContext(Dispatchers.IO) { runCatching { dest.delete() } }
                    }
                }
            }
        }
    }
    fun play(block: TextBlock) {
        if (playingId == block.id) { stopPlayback(); return }
        onAudioWillStart?.invoke()
        stopRecording()
        stopPlayback()
        val name = block.attachment ?: return
        playingId = block.id
        playJob = viewModelScope.launch {
            var preparedPlayer: MediaPlayer? = null
            try {
                val created = withContext(Dispatchers.IO) {
                    val file = store.attachment(name)
                    if (!file.exists()) return@withContext null
                    val p = MediaPlayer()
                    preparedPlayer = p
                    p.setDataSource(file.absolutePath)
                    p
                }
                if (created == null) {
                    if (playingId == block.id) {
                        playingId = null
                        error = "Audio file not found. Check attachment sync."
                    }
                    return@launch
                }
                if (playingId != block.id) {
                    audioCleanupScope.launch { runCatching { created.release() } }
                    return@launch
                }
                player = created
                created.setOnPreparedListener { if (player === it) it.start() }
                created.setOnCompletionListener { if (player === it) stopPlayback() }
                created.setOnErrorListener { mp, _, _ ->
                    if (player === mp) {
                        stopPlayback()
                        error = "Audio could not be played. Check attachment sync."
                    }
                    true
                }
                created.prepareAsync() // Never create or prepare a player just to display an audio block.
            } catch (e: CancellationException) {
                val toRelease = preparedPlayer
                if (toRelease != null) audioCleanupScope.launch { runCatching { toRelease.release() } }
                throw e
            } catch (e: Exception) {
                val toRelease = preparedPlayer
                if (toRelease != null) audioCleanupScope.launch { runCatching { toRelease.release() } }
                if (playingId == block.id) {
                    stopPlayback()
                    error = "Cannot play audio: ${e.message}"
                }
            } finally {
                playJob = null
            }
        }
    }
    fun stopPlayback() {
        playJob?.cancel()
        playJob = null
        val p = player
        player = null
        playingId = null
        if (p != null) {
            audioCleanupScope.launch { runCatching { p.release() } }
        }
    }
    fun leave() {
        val currentDoc = document
        val snapshotBeforeLeave = if (recorder != null) currentDoc else null
        val needsSave = hasPendingLocalEdits()
        val gen = dirtyGeneration
        saveJob?.cancel()
        currentDoc?.let {
            positions[it.id] = scrollIndex to focusId
            store.syncPrefs.edit().putInt("scroll-${it.id}", scrollIndex).putString("focus-${it.id}", focusId).apply()
            if (
                DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                    hasDocument = true,
                    hasPendingLocalEdits = needsSave,
                    dirtyGeneration = gen,
                    lastSavedGeneration = lastSavedGeneration,
                    lastEnqueuedSaveGeneration = lastEnqueuedSaveGeneration
                )
            ) {
                lastEnqueuedSaveGeneration = gen
                store.enqueueSave(it) { lastSavedGeneration = maxOf(lastSavedGeneration, gen) }
            }
        }
        stopRecording(forLeaveDocSnapshot = snapshotBeforeLeave)
        stopPlayback()
    }
    fun dispose() {
        leave()
        viewModelScope.cancel()
    }
    override fun onCleared() { leave() }
}
