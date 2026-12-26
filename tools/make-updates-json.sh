#!/bin/bash
# Writes updates.json, which the app reads to offer updates and to install the optional system helper.
#
# Release steps:
#   1. Raise versionCode/versionName in AndroidManifest.xml (and helper/AndroidManifest.xml if it changed);
#      run build.sh and build-helper.sh, then copy helper/S8RadioHost.apk to apk/S8RadioHost.apk.
#   2. Commit and push (apk/S8Radio.apk and apk/S8RadioHost.apk).
#   3. Run this script, then commit and push updates.json.
#
# Links point at the commit of step 2, so they never change and GitHub's cache can't serve an older file.
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=stavragi/ATOTO-S8-Radio-App
APK=apk/S8Radio.apk
HOST=apk/S8RadioHost.apk
for f in "$APK" "$HOST"; do
    [ -z "$(git status --porcelain -- "$f")" ] || { echo "Commit $f first (step 2)."; exit 1; }
done
git fetch -q origin main
COMMIT=$(git log -1 --format=%H -- "$APK")
git merge-base --is-ancestor "$COMMIT" FETCH_HEAD || { echo "Push the commit to main first (step 2)."; exit 1; }
field() { sed "s/.*$1='\([^']*\)'.*/\1/" <<< "$2"; }
AB=$(aapt dump badging "$APK" | head -1)
HB=$(aapt dump badging "$HOST" | head -1)
cat > updates.json <<J
{
    "app": {
        "version": "$(field versionName "$AB")",
        "code": $(field versionCode "$AB"),
        "url": "https://raw.githubusercontent.com/$REPO/$COMMIT/$APK",
        "sha256": "$(sha256sum "$APK" | cut -d' ' -f1)",
        "size": $(stat -c %s "$APK")
    },
    "helper": {
        "version": "$(field versionName "$HB")",
        "code": $(field versionCode "$HB"),
        "url": "https://raw.githubusercontent.com/$REPO/$COMMIT/$HOST",
        "sha256": "$(sha256sum "$HOST" | cut -d' ' -f1)",
        "size": $(stat -c %s "$HOST")
    }
}
J
cat updates.json
