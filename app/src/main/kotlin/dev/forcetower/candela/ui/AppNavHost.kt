package dev.forcetower.candela.ui

import dev.forcetower.candela.data.LocalNetworkAccess
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import dev.forcetower.candela.PendingOpen
import dev.forcetower.candela.appContainer
import dev.forcetower.candela.data.SessionState
import dev.forcetower.candela.plex.PlexMetadata
import dev.forcetower.candela.plex.PlexServerClient
import dev.forcetower.candela.ui.components.LoadingState
import dev.forcetower.candela.ui.detail.DetailScreen
import dev.forcetower.candela.ui.detail.DetailViewModel
import dev.forcetower.candela.ui.home.HomeScreen
import dev.forcetower.candela.ui.home.HomeViewModel
import dev.forcetower.candela.ui.library.LibraryScreen
import dev.forcetower.candela.ui.library.LibraryViewModel
import dev.forcetower.candela.ui.search.SearchScreen
import dev.forcetower.candela.ui.search.SearchViewModel
import dev.forcetower.candela.ui.servers.ServerPickerScreen
import dev.forcetower.candela.ui.settings.SettingsScreen
import dev.forcetower.candela.ui.show.ShowScreen
import dev.forcetower.candela.ui.show.ShowViewModel
import dev.forcetower.candela.ui.signin.SignInScreen
import kotlinx.serialization.Serializable

sealed interface Route : NavKey {
    @Serializable data object Home : Route

    @Serializable data class Library(val sectionKey: String, val title: String) : Route

    @Serializable data class Show(val ratingKey: String) : Route

    @Serializable data class Detail(val ratingKey: String) : Route

    @Serializable data object Settings : Route

    @Serializable data object Search : Route
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val session = context.appContainer.session
    val state by session.state.collectAsStateWithLifecycle()
    // Local network access first: sign-in, server choice and playback all prefer the home network.
    val scope = rememberCoroutineScope()
    val localNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { session.refreshConnection() }
    }
    LaunchedEffect(Unit) {
        if (!LocalNetworkAccess.isGranted(context)) localNetwork.launch(LocalNetworkAccess.PERMISSION)
    }
    when (val s = state) {
        SessionState.Loading -> LoadingState()
        SessionState.SignedOut -> SignInScreen()
        is SessionState.ChoosingServer -> ServerPickerScreen()
        // A new server gets a fresh back stack.
        is SessionState.Ready -> key(s.server) {
            CompositionLocalProvider(LocalServer provides s.server) { LibraryNavHost(s.server) }
        }
    }
}

@Composable
private fun LibraryNavHost(server: PlexServerClient) {
    val backStack = rememberNavBackStack(Route.Home)

    fun back() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    val previews = LocalContext.current.appContainer.previews

    fun open(item: PlexMetadata) {
        previews.put(item)
        backStack.add(
            when (item.type) {
                "show" -> Route.Show(item.ratingKey)
                "season" -> Route.Show(item.parentRatingKey ?: item.ratingKey)
                else -> Route.Detail(item.ratingKey)
            },
        )
    }

    val pendingOpen = LocalContext.current.appContainer.pendingOpen
    val pending by pendingOpen.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(pending) {
        val route = when (val p = pending) {
            is PendingOpen.Detail -> Route.Detail(p.ratingKey)
            is PendingOpen.Show -> Route.Show(p.ratingKey)
            null -> null
        }
        if (route != null) {
            if (backStack.lastOrNull() != route) backStack.add(route)
            pendingOpen.value = null
        }
    }

    NavDisplay(
        backStack = backStack,
        onBack = { back() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            Motion.rememberScreenDecorator(),
        ),
        transitionSpec = Motion.forward(),
        popTransitionSpec = Motion.back(),
        predictivePopTransitionSpec = Motion.predictiveBack(),
        entryProvider = entryProvider {
            entry<Route.Home> {
                HomeScreen(
                    vm = containerViewModel { HomeViewModel(server) },
                    onOpenItem = ::open,
                    onOpenLibrary = { backStack.add(Route.Library(it.key, it.title)) },
                    onOpenSettings = { backStack.add(Route.Settings) },
                    onOpenSearch = { backStack.add(Route.Search) },
                )
            }
            entry<Route.Library> { route ->
                LibraryScreen(
                    title = route.title,
                    vm = containerViewModel(key = "library-${route.sectionKey}") { LibraryViewModel(server, route.sectionKey) },
                    onOpenItem = ::open,
                    onBack = { back() },
                )
            }
            entry<Route.Show> { route ->
                ShowScreen(
                    vm = containerViewModel(key = "show-${route.ratingKey}") { ShowViewModel(server, route.ratingKey, previews[route.ratingKey]) },
                    onOpenEpisode = {
                        previews.put(it)
                        backStack.add(Route.Detail(it.ratingKey))
                    },
                    onBack = { back() },
                )
            }
            entry<Route.Detail> { route ->
                DetailScreen(
                    vm = containerViewModel(key = "detail-${route.ratingKey}") { DetailViewModel(server, route.ratingKey, previews[route.ratingKey]) },
                    onBack = { back() },
                )
            }
            entry<Route.Settings> { SettingsScreen(onBack = { back() }) }
            entry<Route.Search> {
                SearchScreen(
                    vm = containerViewModel(key = "search") { SearchViewModel(server) },
                    onOpenItem = ::open,
                    onBack = { back() },
                )
            }
        },
    )
}
