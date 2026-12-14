package dev.forcetower.candela

import android.app.Application
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import dev.forcetower.candela.data.PlayerPreferences
import dev.forcetower.candela.data.SessionRepository
import dev.forcetower.candela.data.SettingsStore
import dev.forcetower.candela.player.DeviceCapabilities
import dev.forcetower.candela.player.PlaybackSettings
import dev.forcetower.candela.plex.PlexClientIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency container (the app is small enough not to need a DI framework). */
class AppContainer(val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val settings = SettingsStore(context)

    val capabilities: DeviceCapabilities by lazy { DeviceCapabilities.probe(context) }

    val playbackSettings: StateFlow<PlaybackSettings> =
        settings.playbackSettings.stateIn(appScope, SharingStarted.Eagerly, PlaybackSettings())

    val playerPreferences: StateFlow<PlayerPreferences> =
        settings.playerPreferences.stateIn(appScope, SharingStarted.Eagerly, PlayerPreferences())

    private var identity: PlexClientIdentity? = null

    suspend fun identity(): PlexClientIdentity = identity ?: PlexClientIdentity(
        clientIdentifier = settings.clientId(),
        version = BuildConfig.VERSION_NAME,
        platformVersion = Build.VERSION.RELEASE,
        device = Build.MODEL,
        deviceName = Build.MODEL,
    ).also { identity = it }

    val session = SessionRepository(settings, http, ::identity, appScope)

    /** What lists showed of an item, for the page that opens it. */
    val previews = dev.forcetower.candela.data.PreviewCache()

    /** Progress and watched state go to Plex (debug builds can turn it off for automated tests). */
    @Volatile var reportPlayback = true

    /** A page to open once the library UI is ready (the player returning to a show, debug automation). */
    val pendingOpen = kotlinx.coroutines.flow.MutableStateFlow<PendingOpen?>(null)
}

sealed interface PendingOpen {
    data class Detail(val ratingKey: String) : PendingOpen

    data class Show(val ratingKey: String) : PendingOpen
}

class CandelaApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(applicationContext)
        container.session.restore()
    }

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.http })) }
        .crossfade(true)
        .build()
}

val Context.appContainer: AppContainer get() = (applicationContext as CandelaApplication).container
