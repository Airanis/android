#!/usr/bin/env bash
# Builds the published APK (airanis-generic.properties, release build) and checks it: signed, not debuggable. Usage: AIRANIS_RELEASE_KEY=<file> tools/build-generic.sh [output folder]
# AIRANIS_RELEASE_KEY: a properties file kept out of the repository (storeFile, storePassword, keyAlias, keyPassword).
set -euo pipefail
cd "$(dirname "$0")/.."
: "${AIRANIS_RELEASE_KEY:?a properties file with storeFile, storePassword, keyAlias, keyPassword}"
out="${1:-build}"
empty="$(mktemp -d)"
trap 'rmdir "$empty"' EXIT
# An empty branding folder: this checkout's own images, menus or google-services.json never slip in.
AIRANIS_PROPERTIES="$PWD/airanis-generic.properties" AIRANIS_BRANDING="$empty" bash gradlew -q :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null)}"
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
java -jar "$tools/lib/apksigner.jar" verify "$apk"
manifest="$(find app/build/intermediates/merged_manifests/release -name AndroidManifest.xml | head -1)"
[ -n "$manifest" ] || { echo "no merged manifest to check" >&2; exit 1; }
if grep -q 'android:debuggable="true"' "$manifest"; then echo "debuggable APK" >&2; exit 1; fi
# No telemetry, from the libraries either: known collectors, in the manifest, the code or the native libraries.
trackers='events\.data\.microsoft|TelemetryInitializer|app-measurement|crashlytics|firebaselogging|google-analytics|sentry\.io|appcenter\.ms'
found="$(python3 - "$apk" "$trackers" <<'PY'
import re, sys, zipfile
rule = re.compile(sys.argv[2].encode(), re.I)
with zipfile.ZipFile(sys.argv[1]) as z:
    for n in z.namelist():
        data = z.read(n)
        for m in sorted({x.group().decode() for d in (data, data.replace(b"\0", b"")) for x in rule.finditer(d)}): print(n, m)
PY
)"
[ -z "$found" ] || { echo "telemetry in the APK:" >&2; echo "$found" >&2; exit 1; }
version="$(sed -n 's/^app.version_name=//p' airanis-generic.properties)"
mkdir -p "$out"
cp "$apk" "$out/airanis-$version.apk"
(cd "$out" && sha256sum "airanis-$version.apk" | tee "airanis-$version.apk.sha256")
