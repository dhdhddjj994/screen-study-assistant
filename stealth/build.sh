#!/usr/bin/env sh
set -e
NDK="${ANDROID_NDK_HOME:-$1}"
if [ -z "$NDK" ] || [ ! -f "$NDK/build/cmake/android.toolchain.cmake" ]; then
    echo "Usage: ANDROID_NDK_HOME=/path/to/ndk $0"
    exit 1
fi
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/stealth/build/arm64"
cmake -S "$ROOT/stealth" -B "$BUILD" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 \
    -DCMAKE_BUILD_TYPE=MinSizeRel
cmake --build "$BUILD"
mkdir -p "$ROOT/app/src/main/assets/native"
cp "$BUILD/stealth_daemon" "$ROOT/app/src/main/assets/native/stealth_daemon"
echo "Daemon copied to app/src/main/assets/native/stealth_daemon"
