package dev.forcetower.candela.ui.library

import dev.forcetower.candela.ui.components.listPadding
import dev.forcetower.candela.ui.components.FadingTopAppBar
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.ui.LocalServer
import dev.forcetower.candela.ui.components.ErrorState
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.components.PosterCard
import dev.forcetower.candela.ui.home.progressOf
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LibraryUi(
    val items: List<PlexMetadata> = emptyList(),
    val total: Int? = null,
    val loading: Boolean = true,
    val error: String? = null,
) {
    val canLoadMore: Boolean get() = !loading && error == null && (total == null || items.size < total)
}

class LibraryViewModel(private val server: PlexServerClient, private val sectionKey: String) : ViewModel() {
    private val mutableUi = MutableStateFlow(LibraryUi())
    val ui = mutableUi.asStateFlow()

    init {
        loadMore()
    }

    fun loadMore() {
        val current = mutableUi.value
        if (current.total != null && current.items.size >= current.total) return
        mutableUi.value = current.copy(loading = true, error = null)
        viewModelScope.launch {
            runCatching { server.sectionItems(sectionKey, start = current.items.size, size = PAGE) }
                .onSuccess { page ->
                    mutableUi.value = LibraryUi(
                        items = current.items + page.metadata,
                        total = page.totalSize ?: (current.items.size + page.metadata.size),
                        loading = false,
                    )
                }
                .onFailure { mutableUi.value = current.copy(loading = false, error = it.userMessage()) }
        }
    }

    private companion object {
        const val PAGE = 90
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(title: String, vm: LibraryViewModel, onOpenItem: (PlexMetadata) -> Unit, onBack: () -> Unit) {
    val server = LocalServer.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= gridState.layoutInfo.totalItemsCount - 12
        }
    }
    LaunchedEffect(nearEnd, ui.canLoadMore) { if (nearEnd && ui.canLoadMore) vm.loadMore() }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            FadingTopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        when {
            ui.items.isEmpty() && ui.loading -> LoadingState(Modifier.padding(padding))
            ui.items.isEmpty() && ui.error != null -> ErrorState(ui.error!!, Modifier.padding(padding), onRetry = { vm.loadMore() })
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 108.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = listPadding(padding, horizontal = 16.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ui.items, key = { it.ratingKey }) { item ->
                    PosterCard(
                        title = item.title,
                        subtitle = item.year?.toString(),
                        imageUrl = server.imageUrl(item.thumb, 240, 360),
                        progress = progressOf(item),
                        watched = item.isWatched || (item.leafCount != null && item.leafCount == item.viewedLeafCount),
                        onClick = { onOpenItem(item) },
                    )
                }
                if (ui.loading) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        androidx.compose.foundation.layout.Box(Modifier.padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }
}
