#!/bin/bash
# Builds the standalone system radio gr.s8.radio.direct, signed with the PUBLIC AOSP test key (the key that
# signs this unit's own system apps, so it is granted the system shared UID and can reach libfmjni.so and the
# tuner device). That key is not a secret; it is fetched from the AOSP mirror at build time.
# Usage: ./build-direct.sh /path/to/android.jar   (API 29)
set -euo pipefail
cd "$(dirname "$0")/direct"
JAR=${1:?android.jar}
K=../out-direct/keys
mkdir -p "$K" out
B=https://raw.githubusercontent.com/aosp-mirror/platform_build/android10-release/target/product/security
for f in platform.pk8 platform.x509.pem; do [ -s "$K/$f" ] || curl -sfL -o "$K/$f" "$B/$f"; done
rm -rf out && mkdir -p out/classes out/gen
aapt package -f -m -M AndroidManifest.xml -S res -I "$JAR" -J out/gen
javac -nowarn --release 8 -encoding UTF-8 -cp "$JAR" -d out/classes \
    $(find src out/gen -name '*.java') 2>&1 | grep -v "^Picked up\|warning\|^Note" || true
aapt package -f -M AndroidManifest.xml -S res -I "$JAR" -F out/u.apk
dalvik-exchange --dex --min-sdk-version=26 --output=out/classes.dex out/classes 2>&1 | grep -v "^Picked up" || true
(cd out && aapt add -k u.apk classes.dex >/dev/null)
zipalign -f 4 out/u.apk out/a.apk
apksigner sign --key "$K/platform.pk8" --cert "$K/platform.x509.pem" --v4-signing-enabled false --out S8RadioDirect.apk out/a.apk
apksigner verify --print-certs --min-sdk-version 26 S8RadioDirect.apk | grep -i "SHA-256"
ls -l S8RadioDirect.apk
