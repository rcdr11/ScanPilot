package de.rea.scanpilot

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import de.rea.scanpilot.ui.AppLaunch
import de.rea.scanpilot.ui.ScanPilotNavHost
import de.rea.scanpilot.ui.theme.ScanPilotTheme
import kotlinx.coroutines.flow.MutableStateFlow

open class MainActivity : ComponentActivity() {
    /** Gehört zu diesem Fenster: Ein zweites, älteres ScanPilot-Fenster im Hintergrund darf die Datei nicht abfangen. */
    private val incoming = MutableStateFlow<IncomingShare?>(null)

    /** Gesetzt, wenn der Nutzer die App über ihr Symbol öffnet, auch wenn sie noch im Hintergrund lief. */
    private val launches = MutableStateFlow<AppLaunch?>(null)
    private var leftAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        leftAt = savedInstanceState?.getLong(LEFT_AT) ?: 0L
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            ScanPilotTheme {
                ScanPilotNavHost(incoming, launches)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        leftAt = System.currentTimeMillis()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(LEFT_AT, leftAt)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        if (intent.action == Intent.ACTION_MAIN) {
            launches.value = AppLaunch(awayMs = System.currentTimeMillis() - leftAt)
            return
        }
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val isPdf = intent.type == "application/pdf" || uris.any { contentResolver.getType(it) == "application/pdf" }
        incoming.value = IncomingShare(uris, isPdf)
    }

    private companion object {
        const val LEFT_AT = "leftAt"
    }
}

/** Nimmt geteilte Bilder und PDFs an; verhält sich sonst wie [MainActivity]. */
class ShareActivity : MainActivity()
