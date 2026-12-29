package de.rea.scanpilot.ui.common

import java.io.FileNotFoundException
import java.io.IOException

/** Systemfehler kommen englisch und mit internen Adressen; eigene Meldungen der App sind schon verständlich. */
fun Throwable.userText(): String = when {
    this is SecurityException -> "Kein Zugriff auf die Datei. Bitte wähle sie noch einmal aus."
    this is FileNotFoundException -> "Die Datei wurde nicht gefunden."
    message.orEmpty().contains("ENOSPC") -> "Der Speicher des Geräts ist voll."
    this is IOException -> "Die Datei konnte nicht gelesen oder gespeichert werden."
    else -> message ?: "Unbekannter Fehler"
}
