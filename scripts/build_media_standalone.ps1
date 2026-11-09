param(
    [ValidateSet('benchmark', 'debug')][string]$Variant = 'benchmark',
    [string]$Gradle = $(if ($env:GRADLE_BIN) { $env:GRADLE_BIN } else { 'gradle' }),
    [string]$Python = 'python',
    [string]$Output = '',
    [string]$FixtureBaseUrl = '',
    [switch]$DeviceTests
)
$ErrorActionPreference = 'Stop'
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
    throw 'This APK delivery script is for the authorized Windows local build host.'
}
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$project = Join-Path $repoRoot 'apps/media'
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }
if (-not $sdk -or -not (Test-Path $sdk)) { throw 'Set ANDROID_SDK_ROOT and install Android SDK 36 / Build Tools.' }
if (-not (Get-Command $Gradle -ErrorAction SilentlyContinue)) { throw 'Install Gradle 8.13 or set GRADLE_BIN; no automatic toolchain upgrade.' }
$gradleVersion = (& $Gradle --version | Out-String)
if ($LASTEXITCODE -ne 0 -or $gradleVersion -notmatch 'Gradle 8\.13\b') { throw 'Gradle 8.13 is required (same version as standalone Search).' }
function Invoke-Checked([scriptblock]$Action) {
    & $Action
    if ($LASTEXITCODE -ne 0) { throw "Media build or verification failed (exit $LASTEXITCODE). No successful APK report written." }
}
if (-not $Output) { $Output = Join-Path $project 'evidence/local/windows' }
New-Item -ItemType Directory -Force -Path $Output | Out-Null
$Output = [IO.Path]::GetFullPath($Output)
$variantTask = (Get-Culture).TextInfo.ToTitleCase($Variant)
Invoke-Checked { & $Python (Join-Path $project 'tools/verify_boundary.py') --root $repoRoot }
Invoke-Checked { & $Python -m unittest discover -s (Join-Path $project 'tools') -p 'test_*.py' -v }
Push-Location $project
try {
    $fixtureArgs = @()
    if ($FixtureBaseUrl) { $fixtureArgs += "-PmediaFixtureBaseUrl=$FixtureBaseUrl" }
    Invoke-Checked { & $Gradle ':app:testDebugUnitTest' ":app:lint$variantTask" ":app:assemble$variantTask" '--no-daemon' @fixtureArgs }
    if ($DeviceTests) {
        Invoke-Checked { & $Gradle ':app:connectedDebugAndroidTest' '--no-daemon' }
    }
} finally { Pop-Location }
$apk = Join-Path $project "app/build/outputs/apk/$Variant/app-$Variant.apk"
if (-not (Test-Path $apk)) { throw "Expected APK missing: $apk" }
$buildTools = Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } |
    Sort-Object { [version]($_.Name -replace '-.*$', '') } -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'apksigner.bat not found in Android SDK build-tools.' }
$signature = & (Join-Path $buildTools.FullName 'apksigner.bat') verify --verbose --print-certs $apk 2>&1
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
$signature | Set-Content -LiteralPath (Join-Path $Output 'signature.txt') -Encoding UTF8
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$badging = & $aapt dump badging $apk 2>&1
if ($LASTEXITCODE -ne 0) { throw 'Unable to inspect actual APK package / SDK / native ABIs.' }
$badging | Set-Content -LiteralPath (Join-Path $Output 'apk-badging.txt') -Encoding UTF8
if (($badging | Out-String) -notmatch "package: name='dev.omniflow.media'") { throw 'Wrong application identity in APK.' }
$actualPackage = ($badging | Select-String "^package:").ToString()
if ($actualPackage -notmatch "versionCode='([0-9]+)'.*versionName='([^']+)'") { throw 'Cannot read actual APK version.' }
$actualVersionCode = [int]$Matches[1]
$actualVersionName = $Matches[2]
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($apk)
try {
    $foreignAbi = $zip.Entries | Where-Object { $_.FullName -match '^lib/([^/]+)/' -and $Matches[1] -ne 'arm64-v8a' }
    if ($foreignAbi) { throw 'APK contains a non-ARM64 native ABI.' }
} finally { $zip.Dispose() }
$sha = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
$gitSha = (& git -C $repoRoot rev-parse HEAD).Trim()
$dirty = (& git -C $repoRoot status --porcelain -- apps/media native/android scripts/build_media_standalone.ps1 | Out-String).Trim()
$report = [ordered]@{
    package = 'dev.omniflow.media'; versionName = $actualVersionName; versionCode = $actualVersionCode
    variant = $Variant; signing = 'local debug/test certificate; not production release'
    path = [IO.Path]::GetFullPath($apk); bytes = (Get-Item $apk).Length; sha256 = $sha
    sourceCommit = $gitSha; hasUncommittedMediaChanges = [bool]$dirty
    host = 'Windows'; deviceTestsExecuted = [bool]$DeviceTests
    adaptiveNetworkFixtureEnabled = [bool]$FixtureBaseUrl
    builtAt = (Get-Date).ToUniversalTime().ToString('o')
}
$report | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $Output 'apk-report.json') -Encoding UTF8
Write-Host "Verified $Variant APK: $apk"
Write-Host "SHA-256: $sha"
Write-Host "Evidence: $Output"
if ($Variant -eq 'debug') { Write-Host 'Diagnostic Debug APK; do not use this for optimized startup/size comparisons.' }
