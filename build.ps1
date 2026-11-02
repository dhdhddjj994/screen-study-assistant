param([string]$JdkPath=$env:JAVA_HOME)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$oldJava=$env:JAVA_HOME
$oldPath=$env:Path
try {
    if(!$JdkPath -or $JdkPath -match 'jdk-?8[.\-]') {
        $candidate='C:\Program Files\Microsoft\jdk-21.0.7.6-hotspot'
        if(Test-Path -LiteralPath $candidate){$JdkPath=$candidate}
    }
    if(!$JdkPath -or !(Test-Path -LiteralPath (Join-Path $JdkPath 'bin\java.exe'))){throw 'Set JAVA_HOME to JDK 17+ or pass -JdkPath.'}
    $env:JAVA_HOME=$JdkPath
    $env:Path=(Join-Path $JdkPath 'bin')+';'+$oldPath
    Push-Location $root
    try {
        # Full packaging avoids stale incremental DEX observed on this Windows workspace.
        & '.\gradlew.bat' clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest --no-daemon --no-watch-fs --console=plain
        if($LASTEXITCODE -ne 0){throw 'Build or verification failed; no deliverable copied.'}
        $destination=Join-Path $root 'dist'
        New-Item -ItemType Directory -Path $destination -Force | Out-Null
        $apk=Join-Path $destination 'ScreenStudy-0.6.2-debug.apk'
        Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk') -Destination $apk -Force
        $hash=(Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        Set-Content -LiteralPath ($apk+'.sha256') -Value ($hash+'  '+[IO.Path]::GetFileName($apk)) -Encoding ascii
        Write-Output ('Built: '+$apk)
        Write-Output ('SHA256: '+$hash)
    } finally {Pop-Location}
} finally {$env:JAVA_HOME=$oldJava;$env:Path=$oldPath}
