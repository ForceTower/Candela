package dev.forcetower.candela

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dev.forcetower.candela.ui.AppRoot
import dev.forcetower.candela.ui.theme.CandelaTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        handleDebugIntent(intent)
        setContent {
            CandelaTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AppRoot() }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleDebugIntent(intent)
    }

    /**
     * Debug builds only (package dev.forcetower.candela.debug): drive the app from adb for automated
     * testing and screenshots. See AGENTS.md.
     *
     *   adb shell am start -n dev.forcetower.candela.debug/dev.forcetower.candela.MainActivity \
     *     --es debugServerUrl http://127.0.0.1:32400 --es debugServerToken <token>  # manual connect
     *     --es debugOpen <ratingKey>                                               # open a detail page
     *     --ez debugReportPlayback false     # don't send progress / watched to Plex (until restart)
     *
     * Manual connections only talk to the server itself, never to plex.tv. When MainActivity is
     * already running, `am start` may only bring it to the front and drop these extras; the
     * player takes debugReportPlayback on every launch.
     */
    private fun handleDebugIntent(intent: android.content.Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        val container = appContainer
        val url = intent.getStringExtra("debugServerUrl")
        val token = intent.getStringExtra("debugServerToken")
        if (url != null && token != null) {
            container.appScope.launch { runCatching { container.session.connectManually(url, token) } }
        }
        intent.getStringExtra("debugOpen")?.let { container.pendingOpen.value = PendingOpen.Detail(it) }
        if (intent.hasExtra("debugReportPlayback")) container.reportPlayback = intent.getBooleanExtra("debugReportPlayback", true)
    }
}
