$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Gradle = if ($env:GRADLE_BIN) { $env:GRADLE_BIN } else { "gradle" }
$Sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }
if (-not $Sdk -or -not (Test-Path $Sdk)) { throw "Set ANDROID_SDK_ROOT/ANDROID_HOME and install SDK API 36" }
if (-not (Get-Command $Gradle -ErrorAction SilentlyContinue)) { throw "Gradle 8.13 is required; install it or set GRADLE_BIN" }
& $Gradle -p "$Root/apps/search" :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon
if ($LASTEXITCODE -ne 0) { throw "Search build/test failed (exit code $LASTEXITCODE)" }
Write-Host "APK: $Root/apps/search/app/build/outputs/apk/debug/app-debug.apk"
