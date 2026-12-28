package de.rea.scanpilot

import android.app.Application
import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import de.rea.scanpilot.ai.AiAssistant
import de.rea.scanpilot.ai.AiTasks
import de.rea.scanpilot.ai.ClaudeClient
import de.rea.scanpilot.ai.PageReader
import de.rea.scanpilot.data.DocumentRepository
import de.rea.scanpilot.data.DocumentStore
import de.rea.scanpilot.data.Settings
import de.rea.scanpilot.data.SignatureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/** Von außen geteilte Dateien (Bilder oder PDF), die beim Start importiert werden sollen. */
data class IncomingShare(val uris: List<Uri>, val isPdf: Boolean)

class AppContainer(context: Context) {
    val context: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = Settings(context)
    val store = DocumentStore(context)
    val repository = DocumentRepository(context, store, settings, appScope)
    private val claude = ClaudeClient({ settings.apiKey })
    val assistant = AiAssistant(claude)
    val aiTasks = AiTasks(PageReader(claude), repository, appScope)
    val signatures = SignatureStore(context)
    val incoming = MutableStateFlow<IncomingShare?>(null)
}

class ScanPilotApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        container = AppContainer(this)
    }
}

val Context.container: AppContainer get() = (applicationContext as ScanPilotApp).container
