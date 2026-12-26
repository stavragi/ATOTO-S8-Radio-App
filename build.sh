#!/bin/bash
# Usage: ./build.sh /path/to/android.jar   (API 29; the Robolectric android-all jar works too)
# Needs: javac, aapt, dalvik-exchange (dx), zipalign, apksigner - all in Ubuntu's own packages.
set -euo pipefail
cd "$(dirname "$0")"
JAR=${1:?android.jar}
rm -rf out && mkdir -p out/classes out/gen
aapt package -f -m -M AndroidManifest.xml -S res -I "$JAR" -J out/gen
javac -nowarn --release 8 -encoding UTF-8 -cp "$JAR" -d out/classes src/gr/s8/radio/*.java out/gen/gr/s8/radio/R.java 2>&1 | grep -v "^Picked up\|warning\|^Note" || true
aapt package -f -m -M AndroidManifest.xml -S res -I "$JAR" -F out/u.apk
dalvik-exchange --dex --min-sdk-version=26 --output=out/classes.dex out/classes 2>&1 | grep -v "^Picked up" || true
(cd out && aapt add -k u.apk classes.dex >/dev/null)
zipalign -f 4 out/u.apk out/a.apk
# Android only accepts updates signed with the same key, so never make a new one here.
KEY=radio.keystore
[ -f $KEY ] && [ -f $KEY.pass ] || { echo "$KEY and $KEY.pass are missing: restore them from the backup."; exit 1; }
mkdir -p apk
apksigner sign --ks $KEY --ks-pass file:$KEY.pass --v4-signing-enabled false --out apk/S8Radio.apk out/a.apk
apksigner verify --verbose --min-sdk-version 26 apk/S8Radio.apk | head -4
