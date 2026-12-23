param(
    [string]$Ndk = $env:ANDROID_NDK_HOME
)

$ErrorActionPreference = "Stop"
if (-not $Ndk) {
    Write-Host "Set ANDROID_NDK_HOME to your NDK directory (e.g. C:\Android\ndk\27.2.12479018)."
    exit 1
}
if (-not (Test-Path "$Ndk\build\cmake\android.toolchain.cmake")) {
    Write-Host "android.toolchain.cmake not found under $Ndk\build\cmake. Wrong NDK path?"
    exit 1
}

$root = Split-Path -Parent $PSScriptRoot
$buildDir = Join-Path $PSScriptRoot "build\arm64"
$assetDir = Join-Path $root "app\src\main\assets\native"

cmake -S $PSScriptRoot -B $buildDir -G Ninja `
    -DCMAKE_TOOLCHAIN_FILE="$Ndk\build\cmake\android.toolchain.cmake" `
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 `
    -DCMAKE_BUILD_TYPE=MinSizeRel
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
cmake --build $buildDir
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

New-Item -ItemType Directory -Force -Path $assetDir | Out-Null
Copy-Item (Join-Path $buildDir "stealth_daemon") (Join-Path $assetDir "stealth_daemon") -Force
Write-Host "Daemon copied to app/src/main/assets/native/stealth_daemon"
Write-Host "Next: build the app with Gradle. The binary is now packaged inside the APK."
