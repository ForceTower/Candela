package dev.forcetower.candela.ui.show

import dev.forcetower.candela.ui.components.rowPadding
import androidx.compose.foundation.layout.asPaddingValues
import dev.forcetower.candela.ui.components.safeHorizontalPadding
import dev.forcetower.candela.ui.components.PageChrome
import dev.forcetower.candela.ui.components.heroHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.ui.LocalServer
import dev.forcetower.candela.ui.Loadable
import dev.forcetower.candela.ui.MediaInfo
import dev.forcetower.candela.ui.components.Artwork
import dev.forcetower.candela.ui.components.ErrorState
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.components.ProgressBar
import dev.forcetower.candela.ui.components.WatchedMarker
import dev.forcetower.candela.ui.components.scrimBrush
import dev.forcetower.candela.ui.home.progressOf
import dev.forcetower.candela.ui.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ShowContent(
    val show: PlexMetadata,
    val seasons: List<PlexMetadata>,
    val selectedSeason: PlexMetadata?,
    val episodes: Loadable<List<PlexMetadata>>,
)

/** [preview]: the show as the list that opened it showed it, drawn until the full show arrives. */
class ShowViewModel(private val server: PlexServerClient, private val ratingKey: String, preview: PlexMetadata? = null) : ViewModel() {
    private val mutableContent = MutableStateFlow<Loadable<ShowContent>>(
        preview?.let { Loadable.Data(ShowContent(it, emptyList(), null, Loadable.Loading)) } ?: Loadable.Loading,
    )
    val content = mutableContent.asStateFlow()

    init {
        load()
    }

    fun load() = viewModelScope.launch {
        if (mutableContent.value !is Loadable.Data) mutableContent.value = Loadable.Loading
        runCatching {
            val show = server.metadata(ratingKey) ?: error("Show not found")
            val seasons = server.children(ratingKey).filter { it.type == "season" }
            show to seasons
        }.onSuccess { (show, seasons) ->
            // Open the first season with unwatched episodes.
            val initial = seasons.firstOrNull { (it.viewedLeafCount ?: 0) < (it.leafCount ?: 0) } ?: seasons.firstOrNull()
            mutableContent.value = Loadable.Data(ShowContent(show, seasons, initial, Loadable.Loading))
            initial?.let { selectSeason(it) }
        }.onFailure { mutableContent.value = Loadable.Error(it.userMessage()) }
    }

    fun selectSeason(season: PlexMetadata) {
        val current = (mutableContent.value as? Loadable.Data)?.value ?: return
        mutableContent.value = Loadable.Data(current.copy(selectedSeason = season, episodes = Loadable.Loading))
        viewModelScope.launch {
            val episodes = runCatching { server.children(season.ratingKey) }
                .fold({ Loadable.Data(it) }, { Loadable.Error(it.userMessage()) })
            val latest = (mutableContent.value as? Loadable.Data)?.value ?: return@launch
            if (latest.selectedSeason?.ratingKey == season.ratingKey) {
                mutableContent.value = Loadable.Data(latest.copy(episodes = episodes))
            }
        }
    }
}

@Composable
fun ShowScreen(vm: ShowViewModel, onOpenEpisode: (PlexMetadata) -> Unit, onBack: () -> Unit) {
    val server = LocalServer.current
    val content by vm.content.collectAsStateWithLifecycle()
    when (val state = content) {
        Loadable.Loading -> LoadingState()
        is Loadable.Error -> ErrorState(state.message, onRetry = { vm.load() })
        is Loadable.Data -> {
            val c = state.value
            // Runs under the navigation bar; the last episode rests clear of it.
            val bottomInset = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset + 32.dp)) {
                    item(key = "hero") { ShowHeader(c.show, server) }
                    item(key = "seasons") {
                        LazyRow(
                            contentPadding = rowPadding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(c.seasons, key = { it.ratingKey }) { season ->
                                FilterChip(
                                    selected = season.ratingKey == c.selectedSeason?.ratingKey,
                                    onClick = { vm.selectSeason(season) },
                                    label = { Text(season.title) },
                                )
                            }
                        }
                    }
                    when (val episodes = c.episodes) {
                        Loadable.Loading -> item(key = "loading") {
                            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                        is Loadable.Error -> item(key = "error") { ErrorState(episodes.message) }
                        is Loadable.Data -> items(episodes.value, key = { it.ratingKey }) { episode ->
                            EpisodeRow(episode, server) { onOpenEpisode(episode) }
                        }
                    }
                }
                PageChrome(onBack)
            }
        }
    }
}

@Composable
private fun ShowHeader(show: PlexMetadata, server: PlexServerClient) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(heroHeight())) {
        Artwork(server.imageUrl(show.art ?: show.thumb, 1280, 800), Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(scrimBrush(background)))
        Column(Modifier.align(Alignment.BottomStart).safeHorizontalPadding().padding(16.dp)) {
            Text(show.title, style = MaterialTheme.typography.headlineMedium)
            Text(
                listOfNotNull(show.year?.toString(), show.contentRating, show.childCount?.let { "$it seasons" }).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    show.summary?.takeIf { it.isNotBlank() }?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.safeHorizontalPadding().padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun EpisodeRow(episode: PlexMetadata, server: PlexServerClient, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .safeHorizontalPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(150.dp)) {
            Artwork(
                server.imageUrl(episode.thumb, 400, 225),
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
            )
            if (episode.isWatched) WatchedMarker(Modifier.align(Alignment.TopEnd).padding(4.dp))
            progressOf(episode)?.let { ProgressBar(it, Modifier.align(Alignment.BottomCenter)) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${episode.index ?: "?"}. ${episode.title}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                listOfNotNull(MediaInfo.duration(episode.duration), episode.originallyAvailableAt).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            episode.summary?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
