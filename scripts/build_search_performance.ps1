param([string]$GradleBin = $env:GRADLE_BIN)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$project = Join-Path $root 'apps/search'
if ([string]::IsNullOrWhiteSpace($GradleBin)) {
    $command = Get-Command gradle -ErrorAction SilentlyContinue
    if ($null -eq $command) { throw 'Set GRADLE_BIN to your local Gradle executable. JDK 17 and Android SDK 36 are required.' }
    $GradleBin = $command.Source
}
# Local only: never invokes GitHub Actions, installs an APK, or clears app data.
& $GradleBin -p $project ':app:testDebugUnitTest' ':app:assembleBenchmark' ':app:lintBenchmark' '--no-daemon'
if ($LASTEXITCODE -ne 0) { throw "Search performance build failed (exit $LASTEXITCODE)." }
$apk = Join-Path $project 'app/build/outputs/apk/benchmark/app-benchmark.apk'
if (!(Test-Path $apk)) { throw 'Gradle returned success but the benchmark APK was not found.' }
Write-Output $apk
Write-Warning 'Optimized but locally debug-signed. Compare certificate with the installed preview before any upgrade. NOT production signing or device acceptance.'
