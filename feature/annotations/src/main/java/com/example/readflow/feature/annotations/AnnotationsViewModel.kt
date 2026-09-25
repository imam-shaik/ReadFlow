package com.example.readflow.feature.annotations

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AnnotationsUiState(
    val query: String = "",
    val filter: AnnotationType? = null,
    val items: ResultState<List<Annotation>> = ResultState.Loading,
    val counts: Map<AnnotationType, Int> = emptyMap(),
    val pendingUndoId: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AnnotationsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: AnnotationRepository,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    private val queryFlow = MutableStateFlow("")
    private val filterFlow = MutableStateFlow<AnnotationType?>(null)
    private val undoFlow = MutableStateFlow<String?>(null)

    private val itemsFlow = combine(queryFlow, filterFlow) { query, filter -> query to filter }
        .flatMapLatest { (query, filter) ->
            if (query.isBlank()) repository.observe(bookId, filter)
            else repository.search(bookId, query)
        }

    val uiState: StateFlow<AnnotationsUiState> =
        combine(itemsFlow, queryFlow, filterFlow, repository.observeCounts(bookId), undoFlow) {
                items, query, filter, counts, undoId,
            ->
            AnnotationsUiState(
                query = query,
                filter = filter,
                items = when {
                    items.isEmpty() && query.isBlank() && filter == null ->
                        ResultState.Empty(EmptyReason.NO_ANNOTATIONS)
                    items.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                    else -> ResultState.Success(items)
                },
                counts = counts,
                pendingUndoId = undoId,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AnnotationsUiState())

    fun setQuery(value: String) {
        queryFlow.value = value
    }

    fun setFilter(type: AnnotationType?) {
        filterFlow.value = type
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
}
