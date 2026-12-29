# Releases

## Signaturschlüssel

Android installiert ein Update nur, wenn es mit demselben Schlüssel signiert ist wie die installierte App. Geht der
Schlüssel verloren, sind für bestehende Installationen keine Updates mehr möglich, auch nicht über F-Droid.

| | |
|---|---|
| Alias | `scanpilot` (PKCS12, RSA 4096) |
| Zertifikat | `CN=ScanPilot` |
| SHA-256 | `afa6d256729d39cc553bb3fd335c23ae6e964df21bdcb1bdbb9af986e4e8a0d7` |

Schlüssel und `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`) liegen außerhalb des Repositorys und
gehören nie hinein. Bewahre sie an mindestens zwei sicheren Orten auf.

## Release erstellen

1. In `app/build.gradle.kts` `versionCode` um 1 erhöhen und `versionName` anpassen.
2. Änderungen unter `fastlane/metadata/android/{de-DE,en-US}/changelogs/<versionCode>.txt` eintragen (höchstens 500 Zeichen).
3. Committen und `tools/release.sh` ausführen (Git Bash oder Linux, braucht Docker, JDK und Android SDK).
4. Genau diesen Commit mit `v<Version>` taggen und pushen.
5. Auf GitHub ein Release zum Tag anlegen und `dist/ScanPilot-<Version>.apk` unter genau diesem Namen anhängen.

## Testversionen

`.github/workflows/test-apk.yml` baut bei jeder Änderung an `main` die Test-APK und ersetzt damit das Pre-release `test`
auf GitHub. Sie hat die eigene App-ID `io.github.rcdr11.scanpilot.test` und einen eigenen Test-Schlüssel, der als
GitHub-Secret in der Umgebung `test-apk` liegt (`TEST_KEYSTORE_BASE64`, `TEST_KEYSTORE_PASSWORD`). Der Schlüssel für
Releases gehört nie zu GitHub.

F-Droid beachtet nur Tags der Form `v1.2.3`. Der Tag `test` wird dort übergangen.

## Reproduzierbarkeit

F-Droid baut die App aus dem Quelltext und vergleicht das Ergebnis mit der APK aus dem GitHub-Release. Nur wenn beide bis
auf die Signatur Byte für Byte gleich sind, liefert F-Droid unsere signierte APK aus. Deshalb:

- Veröffentlichte APKs nur mit `tools/release.sh` im Linux-Container bauen. Unter Windows schreibt R8 andere Zeilenenden.
- Die APK entsteht unsigniert und wird erst danach mit `apksigner` signiert.
- `.gitattributes` erzwingt LF-Zeilenenden.
- `dependenciesInfo` und `vcsInfo` sind abgeschaltet, native Bibliotheken werden unverändert übernommen.

Prüfen gegen einen unabhängigen, unsignierten Build desselben Commits
([apksigcopier](https://github.com/obfusk/apksigcopier)):

```sh
apksigcopier compare dist/ScanPilot-<Version>.apk --unsigned andere-unsignierte.apk && echo identisch
```
