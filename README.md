# ATOTO S8 Radio

FM radio app for the ATOTO S8 head unit (FYT platform), with the look of
[TEF6686 Android FM Radio](https://github.com/stavragi/TEF6686-Android-FM-Radio).
It is a separate app: the factory radio stays installed, and both use the unit's own service (`com.syu.ms`).

![Dark theme](docs/preview-dark.png)

(The "LOGO" pictures are samples.)

- **Install:** [`apk/S8Radio.apk`](apk/S8Radio.apk), Android 8 or newer.
- **Updates:** gear → *Ενημερώσεις από το GitHub*. The app reads `updates.json`, downloads the APK, checks its size and SHA-256 and hands it to Android's installer.

## Build

`./build.sh /path/to/android.jar` (API 29). The tools are in Ubuntu's packages: `aapt apksigner zipalign dalvik-exchange` and a JDK.

The APK is signed with `radio.keystore`, password in `radio.keystore.pass`. Both are kept out of this repository:
updates only install over an app signed with the same key, so keep a backup. The release steps are at the top of `tools/make-updates-json.sh`.

`test/` runs with Robolectric. It also needs the interfaces `com.syu.ipc.*` from the head unit's own radio app, which are not included here.
