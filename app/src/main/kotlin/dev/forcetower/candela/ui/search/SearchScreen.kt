package dev.forcetower.candela.ui.search

import dev.forcetower.candela.ui.components.listPadding
import dev.forcetower.candela.ui.components.FadingTopAppBar
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.ui.LocalServer
import dev.forcetower.candela.ui.components.LandscapeCard
import dev.forcetower.candela.ui.components.PosterCard
import dev.forcetower.candela.ui.home.progressOf
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

data class SearchUi(
    val query: String = "",
    val movies: List<PlexMetadata> = emptyList(),
    val shows: List<PlexMetadata> = emptyList(),
    val episodes: List<PlexMetadata> = emptyList(),
    val searching: Boolean = false,
    val error: String? = null,
    /** The query the results belong to (null before the first search). */
    val searched: String? = null,
) {
    val isEmpty: Boolean get() = movies.isEmpty() && shows.isEmpty() && episodes.isEmpty()
}

@OptIn(FlowPreview::class)
class SearchViewModel(private val server: PlexServerClient) : ViewModel() {
    private val query = MutableStateFlow("")
    private val mutableUi = MutableStateFlow(SearchUi())
    val ui = mutableUi.asStateFlow()

    init {
        viewModelScope.launch {
            query.debounce(300).distinctUntilChanged().collectLatest { text ->
                val trimmed = text.trim()
                if (trimmed.length < 2) {
                    mutableUi.value = SearchUi(query = text)
                    return@collectLatest
                }
                mutableUi.value = mutableUi.value.copy(searching = true, error = null)
                runCatching { server.search(trimmed, limit = 40) }
                    .onSuccess { results ->
                        mutableUi.value = mutableUi.value.copy(
                            movies = results.filter { it.type == "movie" },
                            shows = results.filter { it.type == "show" },
                            episodes = results.filter { it.type == "episode" },
                            searching = false,
                            searched = trimmed,
                        )
                    }
                    .onFailure { mutableUi.value = mutableUi.value.copy(searching = false, error = it.userMessage()) }
            }
        }
    }

    fun onQueryChange(text: String) {
        mutableUi.value = mutableUi.value.copy(query = text)
        query.value = text
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(vm: SearchViewModel, onOpenItem: (PlexMetadata) -> Unit, onBack: () -> Unit) {
    val server = LocalServer.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            FadingTopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    TextField(
                        value = ui.query,
                        onValueChange = vm::onQueryChange,
                        placeholder = { Text("Movies, shows and episodes") },
                        singleLine = true,
                        trailingIcon = {
                            if (ui.query.isNotEmpty()) {
                                IconButton(onClick = { vm.onQueryChange("") }) { Icon(Icons.Default.Close, "Clear") }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 108.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = listPadding(padding, horizontal = 16.dp, top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ui.searching) {
                item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
            val message = when {
                ui.error != null -> ui.error
                ui.searched != null && ui.isEmpty && !ui.searching -> "Nothing found for “${ui.searched}”"
                else -> null
            }
            message?.let {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
                }
            }
            posters("Movies", ui.movies) { item ->
                PosterCard(
                    title = item.title,
                    subtitle = item.year?.toString(),
                    imageUrl = server.imageUrl(item.thumb, 240, 360),
                    progress = progressOf(item),
                    watched = item.isWatched,
                    onClick = { onOpenItem(item) },
                )
            }
            posters("Shows", ui.shows) { item ->
                PosterCard(
                    title = item.title,
                    subtitle = item.year?.toString(),
                    imageUrl = server.imageUrl(item.thumb, 240, 360),
                    progress = null,
                    watched = item.leafCount != null && item.leafCount == item.viewedLeafCount,
                    onClick = { onOpenItem(item) },
                )
            }
            if (ui.episodes.isNotEmpty()) {
                header("Episodes")
                items(ui.episodes, key = { "e" + it.ratingKey }, span = { GridItemSpan(2) }) { item ->
                    LandscapeCard(
                        title = item.grandparentTitle ?: item.title,
                        subtitle = listOfNotNull(item.subtitle, item.title.takeIf { item.grandparentTitle != null }).joinToString(" · "),
                        imageUrl = server.imageUrl(item.thumb, 480, 270),
                        progress = progressOf(item),
                        width = androidx.compose.ui.unit.Dp.Unspecified,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpenItem(item) },
                    )
                }
            }
        }
    }
}

private fun LazyGridScope.header(title: String) {
    item(span = { GridItemSpan(maxLineSpan) }, key = "header-$title") {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    }
}

private fun LazyGridScope.posters(title: String, items: List<PlexMetadata>, card: @Composable (PlexMetadata) -> Unit) {
    if (items.isEmpty()) return
    header(title)
    items(items, key = { title + it.ratingKey }) { card(it) }
}
