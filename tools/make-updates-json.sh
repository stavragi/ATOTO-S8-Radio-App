#!/bin/bash
# Writes updates.json, which the app reads to offer updates (gear -> Ενημερώσεις από το GitHub).
#
# Release steps:
#   1. Raise versionCode and versionName in AndroidManifest.xml and run build.sh.
#   2. Commit and push (the new APK is apk/S8Radio.apk).
#   3. Run this script, then commit and push updates.json.
#
# The link points at the commit of step 2, so it never changes and GitHub's cache can't serve an older file.
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=stavragi/ATOTO-S8-Radio-App
APK=apk/S8Radio.apk
[ -z "$(git status --porcelain -- $APK)" ] || { echo "Commit $APK first (step 2)."; exit 1; }
git fetch -q origin main
COMMIT=$(git log -1 --format=%H -- $APK)
git merge-base --is-ancestor "$COMMIT" origin/main || { echo "Push the commit to main first (step 2)."; exit 1; }
BADGING=$(aapt dump badging $APK | head -1)
cat > updates.json <<J
{
    "app": {
        "version": "$(sed "s/.*versionName='\([^']*\)'.*/\1/" <<< "$BADGING")",
        "code": $(sed "s/.*versionCode='\([^']*\)'.*/\1/" <<< "$BADGING"),
        "url": "https://raw.githubusercontent.com/$REPO/$COMMIT/$APK",
        "sha256": "$(sha256sum $APK | cut -d' ' -f1)",
        "size": $(stat -c %s $APK)
    }
}
J
cat updates.json
