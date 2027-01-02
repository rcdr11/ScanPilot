package de.rea.scanpilot.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import de.rea.scanpilot.imaging.ScanFilter
import de.rea.scanpilot.pdf.CompressionLevel
import de.rea.scanpilot.pdf.PageSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Scan-Modus beim Öffnen der App, solange der Nutzer keinen anderen wählt. */
private val DEFAULT_START_MODE = ScanMode.DOCUMENT

data class AppSettings(
    val defaultFilter: ScanFilter = ScanFilter.ENHANCED,
    val pageSize: PageSize = PageSize.A4,
    val compression: CompressionLevel = CompressionLevel.MEDIUM,
    val autoOcr: Boolean = true,
    /** Gewölbte, geknickte Blätter und Buchseiten beim Zuschnitt glatt rechnen. */
    val unbend: Boolean = true,
    val removeFingers: Boolean = true,
    /** Beim Öffnen der App gleich die Kamera zeigen, sobald sie erlaubt ist. */
    val startWithScan: Boolean = true,
    val startMode: ScanMode = DEFAULT_START_MODE,
    val hasApiKey: Boolean = false,
)

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = runCatching {
        EncryptedSharedPreferences.create(
            "secure",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { context.getSharedPreferences("secure_fallback", Context.MODE_PRIVATE) }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val current: AppSettings get() = _state.value

    val apiKey: String? get() = secure.getString(KEY_API, null)?.takeIf { it.isNotBlank() }

    fun setApiKey(key: String?) {
        secure.edit().apply { if (key.isNullOrBlank()) remove(KEY_API) else putString(KEY_API, key.trim()) }.apply()
        _state.value = read()
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        prefs.edit()
            .putString("defaultFilter", next.defaultFilter.name)
            .putString("pageSize", next.pageSize.name)
            .putString("compression", next.compression.name)
            .putBoolean("autoOcr", next.autoOcr)
            .putBoolean("unbend", next.unbend)
            .putBoolean("removeFingers", next.removeFingers)
            .putBoolean("startWithScan", next.startWithScan)
            // Die Vorgabe nicht festschreiben, damit eine spätere Version sie ändern kann.
            .putString("startMode", next.startMode.takeIf { it != DEFAULT_START_MODE }?.name)
            .apply()
        _state.value = next.copy(hasApiKey = apiKey != null)
    }

    private fun read() = AppSettings(
        defaultFilter = enumOr(prefs.getString("defaultFilter", null), ScanFilter.ENHANCED),
        pageSize = enumOr(prefs.getString("pageSize", null), PageSize.A4),
        compression = enumOr(prefs.getString("compression", null), CompressionLevel.MEDIUM),
        autoOcr = prefs.getBoolean("autoOcr", true),
        unbend = prefs.getBoolean("unbend", true),
        removeFingers = prefs.getBoolean("removeFingers", true),
        startWithScan = prefs.getBoolean("startWithScan", true),
        startMode = enumOr(prefs.getString("startMode", null), DEFAULT_START_MODE),
        hasApiKey = apiKey != null,
    )

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().find { it.name == n } } ?: default

    companion object {
        private const val KEY_API = "anthropic_api_key"
    }
}
