#!/usr/bin/env bash
# Baut die Release-APK reproduzierbar im Linux-Container und signiert sie mit dem eigenen Schlüssel.
#
# Ablauf:
#   1. Quellstand des aktuellen Commits (git archive HEAD) im Container aus tools/build-env bauen –
#      dieselbe Umgebung wie auf dem F-Droid-Buildserver. Die APK ist dabei noch unsigniert.
#   2. Auf dem eigenen Rechner mit apksigner signieren (der Schlüssel kommt nie in den Container).
#   F-Droid baut denselben Commit, erhält dieselbe unsignierte APK und kann so unsere Signatur
#   übernehmen (reproduzierbarer Build, siehe docs/RELEASE.md).
#
# Voraussetzungen: Docker, JDK (für apksigner), Android SDK build-tools, keystore.properties.
# Aufruf (Git Bash oder Linux):   tools/release.sh
# Ergebnis:                       dist/ScanPilot-<Version>.apk (+ dist/...-unsigned.apk)
#
# keystore.properties (storeFile, storePassword, keyAlias) wird gesucht in
#   $SCANPILOT_KEYSTORE, ./keystore.properties, ~/.scanpilot-signing/keystore.properties
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1

if [ -n "$(git status --porcelain)" ]; then
    echo "Es gibt nicht committete Änderungen. Gebaut wird der letzte Commit – bitte zuerst committen." >&2
    exit 1
fi

props=""
for f in "${SCANPILOT_KEYSTORE:-}" keystore.properties "$HOME/.scanpilot-signing/keystore.properties"; do
    if [ -n "$f" ] && [ -f "$f" ]; then props="$f"; break; fi
done
[ -n "$props" ] || { echo "keystore.properties nicht gefunden (siehe docs/RELEASE.md)." >&2; exit 1; }
prop() { sed -n "s/^$1=//p" "$props" | tr -d '\r'; }
store_file=$(prop storeFile)
key_alias=$(prop keyAlias)
export SP_STORE_PASS=$(prop storePassword)

sdk_dir=""
if [ -f local.properties ]; then
    sdk_dir=$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null | tr -d '\r' | sed 's/\\:/:/; s/\\\\/\//g')
fi
sdk_dir=${sdk_dir:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
apksigner=$(ls -d "$sdk_dir"/build-tools/*/lib/apksigner.jar 2>/dev/null | sort -V | tail -1)
[ -n "$apksigner" ] || { echo "apksigner.jar nicht gefunden (Android SDK build-tools)." >&2; exit 1; }
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"

version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
mkdir -p dist
unsigned="dist/ScanPilot-$version-unsigned.apk"
out="dist/ScanPilot-$version.apk"
rm -f "$unsigned" "$out" dist/src.tar
git archive --format=tar -o dist/src.tar HEAD

# Windows-Pfad für Docker (Git Bash), sonst normaler Pfad
dist_abs=$(cd dist && (pwd -W 2>/dev/null || pwd))
docker build -q -t scanpilot-build tools/build-env >/dev/null
docker run --rm -v "$dist_abs:/io" -v scanpilot-gradle:/root/.gradle scanpilot-build bash -euc '
    mkdir -p /build/src && cd /build/src && tar -xf /io/src.tar
    ./gradlew --no-daemon -q testDebugUnitTest assembleRelease -Pfdroid
    cp app/build/outputs/apk/release/app-release-unsigned.apk /io/unsigned.apk'
mv dist/unsigned.apk "$unsigned"
rm -f dist/src.tar

# Nur den Signaturblock anhängen (v2/v3): keine JAR-Signatur (v1, erst unter Android 7 nötig) und
# keine Neuausrichtung – sonst ließe sich die Signatur nicht auf den F-Droid-Build übertragen.
"$java_bin" -jar "$apksigner" sign --ks "$store_file" --ks-key-alias "$key_alias" --ks-pass env:SP_STORE_PASS \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --alignment-preserved true \
    --in "$unsigned" --out "$out"
"$java_bin" -jar "$apksigner" verify --print-certs "$out" | grep -E "certificate (DN|SHA-256)"
sha256sum "$unsigned" "$out"
echo "Fertig: $out (gebaut aus Commit $(git rev-parse --short HEAD))"
