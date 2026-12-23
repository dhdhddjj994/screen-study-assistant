Put the cross-compiled `stealth_daemon` binary here before building the APK.

Run `stealth/build.ps1` (Windows) or `stealth/build.sh` (Linux/macOS) with
ANDROID_NDK_HOME set. The script builds the binary for arm64-v8a and copies it
into this directory, after which Gradle packages it into the APK assets.

Without the binary the app still builds and runs, but the stealth mode start
button reports that the native component is missing.
