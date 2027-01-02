package de.rea.scanpilot.ui

/** Die App wurde über ihr Symbol geöffnet; [awayMs]: wie lange sie vorher nicht zu sehen war. */
data class AppLaunch(val awayMs: Long)

/** So lange bleibt ein geöffnetes Dokument stehen, etwa beim kurzen Wechsel in die Mail-App. */
internal const val KEEP_DOCUMENT_MS = 5 * 60_000L

/** Ob beim Öffnen die Kamera erscheinen darf, ohne dem Nutzer eine angefangene Arbeit wegzunehmen. */
internal fun AppLaunch.mayStartScan(route: String?, homeOccupied: Boolean): Boolean = when (route) {
    "home" -> !homeOccupied
    // Nach dem Speichern bleibt das Dokument offen. Beim nächsten Öffnen geht es meist um einen neuen Scan.
    "doc/{docId}", "page/{docId}/{pageId}" -> awayMs >= KEEP_DOCUMENT_MS
    else -> false
}
