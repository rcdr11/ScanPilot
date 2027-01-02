# ScanPilot – Dokumentenscanner mit OCR und KI für Android

Eigenständig entwickelte Scanner-App mit dem Funktionsumfang von Adobe Scan inklusive der Premium-Funktionen.
Es wurde **kein Code, kein Asset und keine Marke von Adobe** übernommen: Die Funktionen wurden aus der öffentlichen
Produktbeschreibung abgeleitet und mit eigenem Code sowie Open-Source-Bibliotheken umgesetzt, ohne Abhängigkeit von Google-Diensten.
Alle Funktionen sind ohne Abo enthalten.

## Funktionen

| Bereich | Adobe Scan (frei / Premium) | ScanPilot |
| --- | --- | --- |
| Scannen | Kantenerkennung, Auto-Aufnahme, Zuschnitt | eigene Kamera (CameraX) mit eigener Live-Kantenerkennung, Auto-Aufnahme nach Antippen bei ruhigem Bild, perspektivischer Entzerrung und Zuschnitt mit Eck- und Kantengriffen – auch nachträglich |
| Start | – | öffnet auf Wunsch direkt die Kamera im gewählten Modus, sobald die Kamera erlaubt ist (Einstellungen) |
| Modi | Dokument, Whiteboard, Buch, Ausweis, Visitenkarte | alle fünf, dazu Automatik (erkennt je Aufnahme Blatt oder Doppelseite); Buch teilt Doppelseiten, Ausweis setzt Vorder-/Rückseite in Originalgröße auf A4 |
| Filter | Auto-Farbe, Graustufen, Whiteboard, Original …, Helligkeit/Kontrast | eigene Pipeline mit Vorschaubildern: Original, Auto-Farbe, Dokument (Schattenentfernung), Graustufen, Schwarzweiß (adaptiver Schwellwert), Whiteboard; Helligkeit und Kontrast je Seite |
| Import | Fotos, PDFs | Fotos (Galerie), PDFs (werden gerendert und wie Scans bearbeitbar), „Teilen mit ScanPilot“ aus anderen Apps |
| Texterkennung | OCR, durchsuchbare PDFs (Premium: höheres Limit) | Tesseract (Deutsch + Englisch) auf dem Gerät ohne Limit, unsichtbare Textebene im PDF, Volltextsuche über alle Dokumente, Text kopieren/korrigieren |
| Seiten | Drehen, Sortieren, Löschen, Hinzufügen | ja, inkl. Pinch-Zoom |
| Markieren & Retusche | Markup, Cleanup, Magic eraser (Premium) | Stift, Marker, Radierer in der Papierfarbe der Stelle (zerstörungsfrei als eigene Ebene) |
| Text bearbeiten (Premium) | Text in Scans ändern | Zeile antippen, neuen Text eingeben: Original wird in Papierfarbe abgedeckt, neuer Text in Schriftfarbe und -größe gesetzt; Textebene, Suche und Exporte werden mit aktualisiert |
| Ausfüllen & Unterschreiben | Fill & Sign | Text einfügen, Unterschrift zeichnen/speichern/platzieren |
| Visitenkarte | Kontakt anlegen | Felder werden erkannt, vorab editierbar, Übergabe ans Adressbuch |
| Kombinieren (Premium) | PDFs zusammenführen | Mehrfachauswahl → „Kombinieren“ |
| Komprimieren (Premium) | PDF verkleinern | drei Stufen (Auflösung + JPEG-Qualität), Größe wird angezeigt |
| Schützen (Premium) | Passwort | AES-256-Verschlüsselung |
| Export (Premium) | Word, Excel, PowerPoint, JPEG | PDF, Word (.docx), Excel (.xlsx, Beträge als echte Zahlen), PowerPoint (.pptx, Seite als Folie, Text durchsuchbar dahinter), Text (.txt), JPG; Speichern unter (Downloads, Drive, OneDrive …), Drucken |
| Ordner | Move | Ordner anlegen, umbenennen, auflösen; Dokumente verschieben und nach Ordner filtern |
| QR-Codes | QR-Code-Scanner | QR-Modus in der Kamera, Links öffnen oder Inhalt kopieren (ZXing, offline) |
| KI-Assistent (Add-on) | Zusammenfassen, Fragen | Claude API (eigener Schlüssel), Schnellaktionen, Streaming-Antworten |
| KI-Texterkennung | – | Claude liest das Bild der Seite, für Fotos und Handschrift; unsichere Stellen werden markiert |
| Neues Dokument mit KI | – | Claude schreibt die Seiten sauber ab, mit Überschriften, Listen und Tabellen; prüfen, korrigieren, als neue PDF (auch in Schreibschrift) oder Word-Datei speichern |

## Aufbau

```text
app/src/main/java/de/rea/scanpilot/
├── data/        Dokumentmodell, JSON-Index, Repository (alle Dokument-Operationen), Einstellungen, Unterschrift
├── imaging/     Kantenerkennung + Entzerrung, Filter, Beleuchtungskorrektur, Buch-/Ausweis-Modus, Bild-I/O
├── ocr/         Tesseract-Texterkennung, Visitenkarten-Parser
├── pdf/         PDF-Erzeugung mit Textebene/Komprimierung/Verschlüsselung (PDFBox), DOCX, PDF-Import, Druck
├── ai/          KI-Funktionen (Claude API): Assistent, Seiten lesen
├── rebuild/     neu erstelltes Dokument: Gliederung, PDF- und Word-Ausgabe
└── ui/          Jetpack-Compose-Oberfläche (Start, Scannen/Zuschneiden, Dokument, Seite, Editor, Text, KI, Unterschrift, Einstellungen)
```

Pro Seite werden gespeichert: Original, gefilterte Fassung, Anmerkungsebene (PNG) und die zusammengesetzte
Endfassung. Filterwechsel und Drehen gehen dadurch nie zulasten der Bildqualität oder der Anmerkungen.

## Bauen

Voraussetzungen: JDK 17, Android SDK (Plattform 35). Dann:

```sh
./gradlew assembleRelease -Ptestsignatur   # app/build/outputs/apk/release/app-<abi>-release.apk (+ universal)
./gradlew testDebugUnitTest                # Unit-Tests
```

Mit `-Ptestsignatur` signiert Gradle mit dem Debug-Schlüssel, das reicht nur zum Ausprobieren. Ohne den Schalter bleiben
die APKs unsigniert.

Veröffentlichte APKs baut und signiert `tools/release.sh`. Der Build ist reproduzierbar, siehe
[docs/RELEASE.md](docs/RELEASE.md).
Store-Texte und Icon liegen unter `fastlane/metadata/android`.

## Lizenz

ScanPilot steht unter der [GNU General Public License, Version 3 oder neuer](LICENSE) (GPL-3.0-or-later). Wer die App
oder eine veränderte Fassung weitergibt, muss den Quellcode unter derselben Lizenz offenlegen, Änderungen kennzeichnen
und den Hinweis auf dieses Ursprungsprojekt erhalten. Den genauen Wortlaut enthält [NOTICE.md](NOTICE.md), die Lizenzen
der Bibliotheken stehen in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

## Hinweise

- **Keine Abhängigkeit von Google-Diensten:** kein Google Play Services, kein Firebase, kein ML Kit. Die App läuft
  auch auf Geräten ohne Google (z. B. GrapheneOS, /e/OS, LineageOS ohne GApps). Kantenerkennung und Entzerrung sind
  eigener Code; die Texterkennung nutzt Tesseract (Apache 2.0) mit den Sprachdaten `tessdata_fast` (Apache 2.0)
  unter `app/src/main/assets/tessdata`. QR-Codes liest ZXing (Apache 2.0, reine Java-Bibliothek – trotz des
  Paketnamens `com.google.zxing` kein Google-Dienst). Ansonsten nur AndroidX-Bibliotheken (Open Source).
- Berechtigungen: Kamera (Scannen) und Internet (nur für die optionalen KI-Funktionen).
- Die KI-Funktionen sind optional und nutzen die Claude API von Anthropic (Modell `claude-opus-5-5`) mit deinem eigenen
  API-Schlüssel, der verschlüsselt auf dem Gerät liegt. Der Assistent sendet den erkannten Text und den Titel des
  geöffneten Dokuments, „Mit KI lesen“ und „Neues Dokument“ senden die Bilder der Seiten. Vor dem ersten Senden warnt
  die App bei jedem Dokument und fragt nach, für Text und Bilder getrennt.
- Ohne KI-Funktionen bleiben alle Scans lokal auf dem Gerät.
