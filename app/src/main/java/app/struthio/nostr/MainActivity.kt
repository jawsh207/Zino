/*
 * The one Android screen Zino runs in. It shows the app, passes nostr: and other links to it (and
 * what a launcher shortcut or home screen widget asked to open), carries requests to and from a signer app, and tells the relays when the app comes to the front
 * or goes away.
 */
package app.struthio.nostr

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import app.struthio.nostr.ui.LocalLanguage
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import app.struthio.nostr.data.SignerBridge
import app.struthio.nostr.data.SignerResult
import app.struthio.nostr.ui.App
import app.struthio.nostr.ui.ZinoTheme
import app.struthio.nostr.widget.Widgets
import kotlinx.coroutines.flow.MutableStateFlow

/** The app's only activity. */
class MainActivity : ComponentActivity() {
    private val app get() = application as ZinoApp
    private val deepLink = MutableStateFlow<String?>(null)

    private val signerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        SignerBridge.answer(
            SignerResult(
                ok = result.resultCode == RESULT_OK,
                rejected = data?.getBooleanExtra("rejected", false) == true,
                result = data?.getStringExtra("result"),
                event = data?.getStringExtra("event"),
                packageName = data?.getStringExtra("package"),
                id = data?.getStringExtra("id"),
            ),
        )
    }

    private val openSigner: (Intent) -> Unit = { signerLauncher.launch(it) }

    /** Sets up the screen, the signer app bridge and the first link, then shows the app. */
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        SignerBridge.launch = openSigner
        // Only the first time: Android gives a rebuilt activity its old intent, already acted on.
        if (savedInstanceState == null) {
            app.openAccountOf(intent)
            deepLink.value = Shortcuts.linkOf(intent)
        }
        setContent {
            // Text is looked up without Compose knowing, so a new language has to redraw everything.
            CompositionLocalProvider(LocalLanguage provides LocalConfiguration.current.locales.toLanguageTags()) {
                ZinoTheme {
                    val core by app.current.collectAsState()
                    // A switch to another account starts the screens afresh, with nothing carried over.
                    core?.let { key(it) { App(it, deepLink) } }
                }
            }
        }
    }

    /**
     * Light/dark, text size, display size and language changes are handled in place rather than
     * by rebuilding the activity, which would drop every open screen and land back on Home.
     * Compose redraws itself; the system bar icons need telling.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    /** A link, shortcut or widget opened while Zino was already running. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        app.openAccountOf(intent)
        deepLink.value = Shortcuts.linkOf(intent)
    }

    /** This activity is gone, so it can't open the signer app any more. */
    override fun onDestroy() {
        super.onDestroy()
        if (SignerBridge.launch === openSigner) SignerBridge.launch = null
    }

    /** The app came to the front: relays may connect. */
    override fun onStart() {
        super.onStart()
        app.appStarted()
    }

    /** The app went away: relays disconnect once idle, and widgets show what was just loaded. */
    override fun onStop() {
        super.onStop()
        app.appStopped()
        Widgets.update(this)
    }
}
