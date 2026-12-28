# Rezept für fdroiddata

`metadata.yml` ist der Entwurf für den Merge Request bei <https://gitlab.com/fdroid/fdroiddata>.
Dort heißt die Datei `metadata/io.github.rcdr11.scanpilot.yml`. Vor dem Einreichen bei `commit` eintragen: vollständiger Hash des Commits mit dem Tag `v1.0.0`

Das Repository muss dafür öffentlich sein, und zum Tag muss es ein GitHub-Release mit der APK `ScanPilot-<Version>.apk`
geben (siehe [RELEASE.md](../RELEASE.md)). F-Droid baut die App nach und liefert unsere signierte APK aus, wenn beide
übereinstimmen. `Binaries` und `AllowedAPKSigningKeys` müssen deshalb schon im ersten Antrag stehen.
