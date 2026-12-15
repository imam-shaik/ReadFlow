package com.example.readflow.feature.annotations

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationExport
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AnnotationsUiState(
    val query: String = "",
    val filter: AnnotationType? = null,
    val colourFilter: Int? = null,
    val dateFilter: AnnotationDateFilter = AnnotationDateFilter.ANY,
    val sort: AnnotationSort = AnnotationSort.READING_ORDER,
    val items: ResultState<List<Annotation>> = ResultState.Loading,
    /**
     * F14.1: payload interpretation is hoisted out of composition. The map
     * contains only rows that need a visible read-only explanation.
     */
    val objectReadOnlyReasons: Map<String, ObjectPayloadReadOnlyReason> = emptyMap(),
    val counts: Map<AnnotationType, Int> = emptyMap(),
    /** F9.6 (RP-156): ids covered by the open undo window (1..n). */
    val pendingUndoIds: List<String> = emptyList(),
    /** Keyed undo window: bumped whenever it is (re)opened, so the screen's
     *  snackbar effect re-fires for a rapid second delete (RP-160 lesson). */
    val undoRevision: Int = 0,
    val exportInFlight: Boolean = false,
    val exportReady: File? = null,
    val exportFailed: Boolean = false,
)

/** Repository rows plus their off-main-thread payload classification. */
private data class ClassifiedAnnotations(
    val annotations: List<Annotation>,
    val objectReadOnlyReasons: Map<String, ObjectPayloadReadOnlyReason>,
)

/**
 * F9.6 (RP-156): one undo window covers a batch — a single-row delete, a
 * "delete all in tab" sweep, and any notes detached by "keep note" (which
 * the undo must remove again).
 */
internal data class UndoBatch(
    val ids: List<String>,
    val createdNoteIds: List<String> = emptyList(),
    val revision: Int = 0,
)

/** F9.1 sort: reading order (the spec default) or by creation date. */
enum class AnnotationSort { READING_ORDER, DATE }

/**
 * F9.1 date facet — rolling windows rather than calendar days, so the filter
 * is timezone-independent and free of magic numbers ([MILLIS_PER_DAY] and the
 * window lengths are named constants on the enum).
 */
enum class AnnotationDateFilter(val windowDays: Int?) {
    ANY(null),
    LAST_7_DAYS(7),
    LAST_30_DAYS(30);

    fun cutoff(now: Long): Long? = windowDays?.let { now - it * MILLIS_PER_DAY }
}

private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000

/** RP-187: export failures log their cause under this tag (bound by the failure test). */
internal const val EXPORT_LOG_TAG = "AnnotationsExport"

/**
 * F9.1 colour/date filtering and sort, applied to the *already numbered*
 * list the repository emits, so display numbers stay the global sequence
 * (D9/ADR-004) no matter how the view is narrowed or reordered.
 */
internal fun List<Annotation>.withFacets(
    colour: Int?,
    dateFilter: AnnotationDateFilter,
    sort: AnnotationSort,
    now: Long,
): List<Annotation> {
    val cutoff = dateFilter.cutoff(now)
    val filtered = filter { annotation ->
        (colour == null || annotation.color == colour) &&
            (cutoff == null || annotation.createdAt >= cutoff)
    }
    return when (sort) {
        AnnotationSort.READING_ORDER -> filtered
        AnnotationSort.DATE -> filtered.sortedWith(
            compareByDescending<Annotation> { it.createdAt }.thenBy { it.displayNumber },
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AnnotationsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val appContext: Context,
    private val repository: AnnotationRepository,
    private val bookRepository: BookRepository,
    private val fileStore: FileStore,
    private val pdfExporter: AnnotationPdfExporter,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    private val queryFlow = MutableStateFlow("")
    private val filterFlow = MutableStateFlow<AnnotationType?>(null)
    private val colourFlow = MutableStateFlow<Int?>(null)
    private val dateFilterFlow = MutableStateFlow(AnnotationDateFilter.ANY)
    private val sortFlow = MutableStateFlow(AnnotationSort.READING_ORDER)
    private val undoFlow = MutableStateFlow<UndoBatch?>(null)
    private val exportInFlight = MutableStateFlow(false)
    private val exportReady = MutableStateFlow<File?>(null)
    private val exportFailed = MutableStateFlow(false)

    private val itemsFlow = combine(queryFlow, filterFlow) { query, filter -> query to filter }
        .flatMapLatest { (query, filter) ->
            // RP-148: the selected type must survive typing a query, so the
            // search branch receives the filter too.
            if (query.isBlank()) repository.observe(bookId, filter)
            else repository.search(bookId, query, filter)
        }
        .map { annotations ->
            // JSON classification is domain work and may inspect a hostile
            // restored payload. Keep it off the main thread and publish only
            // the immutable reasons needed by the UI.
            withContext(Dispatchers.Default) {
                val reasons = annotations.mapNotNull { annotation ->
                    annotation.objectPayloadReadOnlyReason()?.let { reason ->
                        annotation.id to reason
                    }
                }.toMap()
                ClassifiedAnnotations(
                    annotations = annotations,
                    objectReadOnlyReasons = reasons,
                )
            }
        }

    val uiState: StateFlow<AnnotationsUiState> =
        combine(
            itemsFlow,
            queryFlow,
            filterFlow,
            repository.observeCounts(bookId),
            undoFlow,
            exportInFlight,
            exportReady,
            exportFailed,
            colourFlow,
            dateFilterFlow,
            sortFlow,
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val classified = values[0] as ClassifiedAnnotations
            @Suppress("UNCHECKED_CAST")
            val counts = values[3] as Map<AnnotationType, Int>
            val query = values[1] as String
            val filter = values[2] as AnnotationType?
            val undo = values[4] as UndoBatch?
            val colour = values[8] as Int?
            val dateFilter = values[9] as AnnotationDateFilter
            val sort = values[10] as AnnotationSort
            val visible = classified.annotations.withFacets(
                colour = colour,
                dateFilter = dateFilter,
                sort = sort,
                now = System.currentTimeMillis(),
            )
            // NO_ANNOTATIONS means the book itself has none; everything a
            // facet could narrow away is "no results" (F9.1 filters).
            val facetsIdle = query.isBlank() && filter == null &&
                colour == null && dateFilter == AnnotationDateFilter.ANY
            AnnotationsUiState(
                query = query,
                filter = filter,
                colourFilter = colour,
                dateFilter = dateFilter,
                sort = sort,
                items = when {
                    visible.isEmpty() && classified.annotations.isEmpty() && facetsIdle ->
                        ResultState.Empty(EmptyReason.NO_ANNOTATIONS)
                    visible.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                    else -> ResultState.Success(visible)
                },
                objectReadOnlyReasons = classified.objectReadOnlyReasons,
                counts = counts,
                pendingUndoIds = undo?.ids.orEmpty(),
                undoRevision = undo?.revision ?: 0,
                exportInFlight = values[5] as Boolean,
                exportReady = values[6] as File?,
                exportFailed = values[7] as Boolean,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AnnotationsUiState())

    fun setQuery(value: String) {
        queryFlow.value = value
    }

    fun setFilter(type: AnnotationType?) {
        filterFlow.value = type
    }

    /** F9.1 colour facet — `null` clears it (any colour). */
    fun setColourFilter(color: Int?) {
        colourFlow.value = color
    }

    /** F9.1 date facet — rolling window; `ANY` clears it. */
    fun setDateFilter(filter: AnnotationDateFilter) {
        dateFilterFlow.value = filter
    }

    /** F9.1 sort — reading order is the spec default, date is opt-in. */
    fun setSort(sort: AnnotationSort) {
        sortFlow.value = sort
    }

    fun delete(annotation: Annotation) {
        viewModelScope.launch {
            repository.softDelete(annotation.id)
            openUndoWindow(listOf(annotation.id))
        }
    }

    /**
     * F9.6 (RP-156) "Keep note": the attachment-bearing row is soft-deleted
     * but its writing survives as a standalone NOTE pinned at the same place
     * (F9.3), so deleting a highlight can never silently destroy a note. The
     * undo window records the detached note too — Undo reverts both sides.
     */
    fun deleteKeepingNote(annotation: Annotation) {
        val note = annotation.noteText
        val colour = annotation.color
        viewModelScope.launch {
            repository.softDelete(annotation.id)
            val created = if (!note.isNullOrBlank()) {
                repository.create(
                    bookId = annotation.bookId,
                    type = AnnotationType.NOTE,
                    anchorJson = annotation.anchorJson,
                    sortKey = annotation.sortKey,
                    quote = null,
                    noteText = note,
                    color = colour,
                ).id
            } else {
                null
            }
            openUndoWindow(
                ids = listOf(annotation.id),
                createdNoteIds = listOfNotNull(created),
            )
        }
    }

    /**
     * F9.6 (RP-156) "Delete all in tab": soft-deletes exactly what the user
     * is looking at (query + type tab + colour/date facets — the same
     * WYSIWYG rule the export follows) under one batched undo window. The
     * screen confirms before calling this.
     */
    fun deleteAllInCurrentView() {
        viewModelScope.launch {
            val query = queryFlow.value
            val base = if (query.isBlank()) {
                repository.observe(bookId, filterFlow.value).first()
            } else {
                repository.search(bookId, query, filterFlow.value).first()
            }
            val visible = base.withFacets(
                colour = colourFlow.value,
                dateFilter = dateFilterFlow.value,
                sort = sortFlow.value,
                now = System.currentTimeMillis(),
            )
            if (visible.isEmpty()) return@launch
            visible.forEach { repository.softDelete(it.id) }
            openUndoWindow(visible.map { it.id })
        }
    }

    fun undoDelete() {
        val batch = undoFlow.value ?: return
        viewModelScope.launch {
            batch.ids.forEach { repository.undoDelete(it) }
            // "Keep note" detached a note — Undo removes it again so the
            // screen is exactly as it was before the delete.
            batch.createdNoteIds.forEach { repository.softDelete(it) }
            undoFlow.value = null
        }
    }

    fun clearUndo() {
        undoFlow.value = null
    }

    /** Merges into an already-open window (rapid deletes never clobber an
     *  earlier undo — the RP-160 lesson, keyed by a bumped revision). */
    private fun openUndoWindow(ids: List<String>, createdNoteIds: List<String> = emptyList()) {
        undoFlow.update { current ->
            UndoBatch(
                ids = (current?.ids.orEmpty() + ids).distinct(),
                createdNoteIds = (current?.createdNoteIds.orEmpty() + createdNoteIds).distinct(),
                revision = (current?.revision ?: 0) + 1,
            )
        }
    }

    /**
     * Issue #5/F9.7: renders the export into app-private storage, then hands the
     * file to the screen which launches SAF CREATE_DOCUMENT at [destination] —
     * the app never needs external storage permissions (N-permissions).
     */
    fun exportPdf(destination: Uri) {
        export(ExportFormat.PDF, destination)
    }

    fun exportMarkdown(destination: Uri) {
        export(ExportFormat.MARKDOWN, destination)
    }

    fun exportJson(destination: Uri) {
        export(ExportFormat.JSON, destination)
    }

    fun exportHtml(destination: Uri) {
        export(ExportFormat.HTML, destination)
    }

    private fun export(format: ExportFormat, destination: Uri) {
        if (exportInFlight.value) return
        viewModelScope.launch {
            exportInFlight.value = true
            exportFailed.value = false
            var staged: File? = null
            var completed = false
            try {
                val book = bookRepository.get(bookId)
                // RP-149: the export follows the type tab the user is looking
                // at instead of silently reverting to every annotation; RP-151
                // extends that "what you see is what you export" rule to the
                // colour/date facets (identity when every facet is idle).
                val items = repository.observe(bookId, filterFlow.value).first().withFacets(
                    colour = colourFlow.value,
                    dateFilter = dateFilterFlow.value,
                    sort = sortFlow.value,
                    now = System.currentTimeMillis(),
                )
                // RP-187: the target is tracked before any byte is written, so a
                // half-written staged file can always be cleaned up on failure.
                val written = fileStore.annotationsDir.resolve(exportFileName(format))
                staged = written
                withContext(Dispatchers.IO) {
                    when (format) {
                        ExportFormat.PDF -> {
                            pdfExporter.export(
                                items = items,
                                bookTitle = book?.title ?: bookId,
                                target = written,
                            )
                        }
                        ExportFormat.MARKDOWN, ExportFormat.JSON, ExportFormat.HTML -> {
                            // RP-046: the exporter numbers the sequence itself, so no
                            // format can ever write displayNumber 0.
                            val title = book?.title ?: bookId
                            val payload = when (format) {
                                ExportFormat.MARKDOWN ->
                                    AnnotationExport.toMarkdown(items, title)
                                ExportFormat.HTML ->
                                    AnnotationExport.toHtml(items, title)
                                else ->
                                    AnnotationExport.toJson(items, title)
                            }
                            fileStore.writeAtomic(written, payload.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                copyToSaf(written, destination)
                exportReady.value = written
                completed = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // RP-187: the cause is logged, never swallowed.
                android.util.Log.e(EXPORT_LOG_TAG, "annotations export failed (${format.extension})", e)
                exportFailed.value = true
            } finally {
                // RP-187: only a success keeps the staged file (the screen still
                // points at it); every other exit owns no orphan copy.
                if (!completed) staged?.let { runCatching { it.delete() } }
                exportInFlight.value = false
            }
        }
    }

    /** Streams the staged private file into the user-picked SAF destination. */
    private suspend fun copyToSaf(source: File, destination: Uri) = withContext(Dispatchers.IO) {
        appContext.contentResolver.openOutputStream(destination, "wt")?.use { out ->
            source.inputStream().use { input -> input.copyTo(out) }
            out.flush()
        } ?: throw IllegalStateException("Couldn't open export destination")
    }

    fun consumeExportReady() {
        exportReady.value = null
    }

    fun consumeExportFailure() {
        exportFailed.value = false
    }

    /** Namespaced staged filename so parallel exports of different formats never collide. */
    private fun exportFileName(format: ExportFormat): String = "$bookId-annotations.${format.extension}"

    private enum class ExportFormat(val extension: String) {
        PDF("pdf"),
        MARKDOWN("md"),
        JSON("json"),
        HTML("html"),
    }
}
