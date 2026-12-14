package dev.forcetower.candela.ui.home

import androidx.compose.ui.Alignment
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import dev.forcetower.candela.ui.components.rowPadding
import dev.forcetower.candela.ui.components.FadingTopAppBar
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.plex.PlexDirectory
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.ui.LocalServer
import dev.forcetower.candela.ui.Loadable
import dev.forcetower.candela.ui.components.ErrorState
import dev.forcetower.candela.ui.components.HorizontalRow
import dev.forcetower.candela.ui.components.LandscapeCard
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.components.PosterCard
import dev.forcetower.candela.ui.components.SectionHeader
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LibraryRow(val section: PlexDirectory, val items: List<PlexMetadata>)

data class HomeContent(
    val sections: List<PlexDirectory>,
    val continueWatching: List<PlexMetadata>,
    val rows: List<LibraryRow>,
)

class HomeViewModel(private val server: PlexServerClient) : ViewModel() {
    private val mutableContent = MutableStateFlow<Loadable<HomeContent>>(Loadable.Loading)
    val content = mutableContent.asStateFlow()
    private val mutableRefreshing = MutableStateFlow(false)
    val refreshing = mutableRefreshing.asStateFlow()

    init {
        load()
    }

    fun refresh() = viewModelScope.launch {
        mutableRefreshing.value = true
        fetch()
        mutableRefreshing.value = false
    }

    fun load() = viewModelScope.launch {
        mutableContent.value = Loadable.Loading
        fetch()
    }

    private suspend fun fetch() {
        mutableContent.value = runCatching {
            coroutineScope {
                val sections = server.sections().filter { it.type == "movie" || it.type == "show" }
                val continueWatching = async { runCatching { server.continueWatching() }.getOrDefault(emptyList()) }
                val rows = sections.map { section ->
                    async {
                        val items = runCatching { server.recentlyAdded(section.key, size = 40) }.getOrDefault(emptyList())
                        // Show libraries return episodes: one card per show, newest first.
                        LibraryRow(section, items.distinctBy { it.grandparentRatingKey ?: it.parentRatingKey ?: it.ratingKey }.take(20))
                    }
                }
                HomeContent(sections, continueWatching.await(), rows.awaitAll().filter { it.items.isNotEmpty() })
            }
        }.fold({ Loadable.Data(it) }, { Loadable.Error(it.userMessage()) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onOpenItem: (PlexMetadata) -> Unit,
    onOpenLibrary: (PlexDirectory) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit,
) {
    val server = LocalServer.current
    val content by vm.content.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            FadingTopAppBar(
                title = {
                    Text("Candela")
                },
                actions = {
                    Text(server.connection.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconButton(onClick = onOpenSearch) { Icon(Icons.Default.Search, "Search") }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        when (val state = content) {
            Loadable.Loading -> LoadingState(Modifier.padding(padding))
            is Loadable.Error -> ErrorState(state.message, Modifier.padding(padding), onRetry = { vm.load() })
            is Loadable.Data -> {
                // The list runs under the bars; only the refresh indicator sits below the top bar.
                val refreshState = rememberPullToRefreshState()
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = { vm.refresh() },
                    state = refreshState,
                    indicator = {
                        PullToRefreshDefaults.Indicator(
                            state = refreshState,
                            isRefreshing = refreshing,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding()),
                        )
                    },
                ) {
                    HomeContentList(
                        state.value,
                        server,
                        PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
                        onOpenItem,
                        onOpenLibrary,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeContentList(
    content: HomeContent,
    server: PlexServerClient,
    contentPadding: PaddingValues,
    onOpenItem: (PlexMetadata) -> Unit,
    onOpenLibrary: (PlexDirectory) -> Unit,
) {
    // Rows and headers keep clear of the display cutout themselves (rowPadding / SectionHeader),
    // so carousels can scroll edge to edge.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
        item(key = "libraries") {
            LazyRow(
                contentPadding = rowPadding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(content.sections, key = { it.key }) { section ->
                    FilterChip(selected = false, onClick = { onOpenLibrary(section) }, label = { Text(section.title) })
                }
            }
        }
        if (content.continueWatching.isNotEmpty()) {
            item(key = "continue-header") { SectionHeader("Continue watching") }
            item(key = "continue") {
                HorizontalRow(content.continueWatching, key = { it.ratingKey }) { item ->
                    val isEpisode = item.type == "episode"
                    LandscapeCard(
                        title = if (isEpisode) item.grandparentTitle ?: item.title else item.title,
                        subtitle = if (isEpisode) listOfNotNull(item.subtitle, item.title).joinToString(" · ") else item.year?.toString(),
                        imageUrl = server.imageUrl(item.art ?: item.thumb, 520, 292),
                        progress = progressOf(item),
                        onClick = { onOpenItem(item) },
                    )
                }
            }
        }
        content.rows.forEach { row ->
            item(key = "header-${row.section.key}") {
                SectionHeader("Recently added · ${row.section.title}") {
                    TextButton(onClick = { onOpenLibrary(row.section) }) { Text("See all") }
                }
            }
            item(key = "row-${row.section.key}") {
                HorizontalRow(row.items, key = { it.ratingKey }) { item ->
                    val isEpisode = item.type == "episode"
                    val showKey = item.grandparentRatingKey ?: item.parentRatingKey
                    PosterCard(
                        title = if (isEpisode) item.grandparentTitle ?: item.title else item.title,
                        subtitle = item.subtitle,
                        imageUrl = server.imageUrl(if (isEpisode) item.grandparentThumb ?: item.thumb else item.thumb, 240, 360),
                        width = 120.dp,
                        watched = item.isWatched,
                        onClick = {
                            if (isEpisode && showKey != null) {
                                // The episode's show, with what the episode knows about it for the page's header.
                                onOpenItem(
                                    PlexMetadata(
                                        ratingKey = showKey,
                                        type = "show",
                                        title = item.grandparentTitle.orEmpty(),
                                        thumb = item.grandparentThumb,
                                        art = item.grandparentArt,
                                    ),
                                )
                            } else {
                                onOpenItem(item)
                            }
                        },
                    )
                }
            }
        }
    }
}

fun progressOf(item: PlexMetadata): Float? {
    val offset = item.viewOffset ?: return null
    val duration = item.duration ?: return null
    return if (duration > 0 && offset > 0) offset.toFloat() / duration else null
}
