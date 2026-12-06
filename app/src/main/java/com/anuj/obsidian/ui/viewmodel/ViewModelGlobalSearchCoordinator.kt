package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.GlobalSearchResultsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

internal class ViewModelGlobalSearchCoordinator(
    scope: CoroutineScope,
    coalescedTracksFlow: StateFlow<List<DownloadedTrack>>
) {
    private val _globalSearchQuery = MutableStateFlow("")
    val globalSearchQuery: StateFlow<String> = _globalSearchQuery.asStateFlow()

    private val _globalSearchFilter = MutableStateFlow(GlobalSearchFilter.ALL)
    val globalSearchFilter: StateFlow<GlobalSearchFilter> = _globalSearchFilter.asStateFlow()

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val globalSearchResults: StateFlow<GlobalSearchResultsState> = combine(
        coalescedTracksFlow,
        _globalSearchQuery.debounce { query -> if (query.isBlank()) 0L else 140L }.distinctUntilChanged(),
        _globalSearchFilter
    ) { allTracks, query, filter ->
        Triple(allTracks, query, filter)
    }
        .mapLatest { (allTracks, query, filter) ->
            ViewModelLibraryFlows.buildGlobalSearchResults(allTracks, query, filter)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), GlobalSearchResultsState())

    fun setGlobalSearchQuery(query: String) {
        _globalSearchQuery.value = query
    }

    fun setGlobalSearchFilter(filter: GlobalSearchFilter) {
        _globalSearchFilter.value = filter
    }

    fun setGlobalSearchFilter(filter: String) {
        val parsed = GlobalSearchFilter.entries.firstOrNull {
            it.name.equals(filter, ignoreCase = true) || it.label.equals(filter, ignoreCase = true)
        } ?: GlobalSearchFilter.ALL
        _globalSearchFilter.value = parsed
    }
}
