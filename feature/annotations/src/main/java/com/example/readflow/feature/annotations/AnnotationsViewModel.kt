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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AnnotationsUiState(
    val query: String = "",
    val filter: AnnotationType? = null,
    val colourFilter: Int? = null,
    val dateFilter: AnnotationDateFilter = AnnotationDateFilter.ANY,
    val sort: AnnotationSort = AnnotationSort.READING_ORDER,
    val items: ResultState<List<Annotation>> = ResultState.Loading,
    val counts: Map<AnnotationType, Int> = emptyMap(),
    val pendingUndoId: String? = null,
    val exportInFlight: Boolean = false,
    val exportReady: File? = null,
    val exportFailed: Boolean = false,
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
    private val undoFlow = MutableStateFlow<String?>(null)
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
            val items = values[0] as List<Annotation>
            @Suppress("UNCHECKED_CAST")
            val counts = values[3] as Map<AnnotationType, Int>
            val query = values[1] as String
            val filter = values[2] as AnnotationType?
            val undoId = values[4] as String?
            val colour = values[8] as Int?
            val dateFilter = values[9] as AnnotationDateFilter
            val sort = values[10] as AnnotationSort
            val visible = items.withFacets(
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
                    visible.isEmpty() && items.isEmpty() && facetsIdle ->
                        ResultState.Empty(EmptyReason.NO_ANNOTATIONS)
                    visible.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                    else -> ResultState.Success(visible)
                },
                counts = counts,
                pendingUndoId = undoId,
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
            undoFlow.value = annotation.id
        }
    }

    fun undoDelete() {
        val id = undoFlow.value ?: return
        viewModelScope.launch {
            repository.undoDelete(id)
            undoFlow.value = null
        }
    }

    fun clearUndo() {
        undoFlow.value = null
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
                val staged = withContext(Dispatchers.IO) {
                    when (format) {
                        ExportFormat.PDF -> {
                            val target = fileStore.annotationsDir.resolve(exportFileName(format))
                            pdfExporter.export(
                                items = items,
                                bookTitle = book?.title ?: bookId,
                                target = target,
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
                            val target = fileStore.annotationsDir.resolve(exportFileName(format))
                            fileStore.writeAtomic(target, payload.toByteArray(Charsets.UTF_8))
                            target
                        }
                    }
                }
                copyToSaf(staged, destination)
                exportReady.value = staged
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                exportFailed.value = true
            } finally {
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
