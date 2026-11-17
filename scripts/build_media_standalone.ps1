param(
    [ValidateSet('benchmark', 'debug')][string]$Variant = 'benchmark',
    [string]$Gradle = $(if ($env:GRADLE_BIN) { $env:GRADLE_BIN } else { 'gradle' }),
    [string]$Python = 'python',
    [string]$Output = '',
    [string]$FixtureBaseUrl = '',
    [switch]$DeviceTests
)
$ErrorActionPreference = 'Stop'
function Throw-NativeFailure([string]$Step, [int]$ExitCode) {
    $failure = [InvalidOperationException]::new("$Step failed (exit $ExitCode). No successful APK report written.")
    $failure.Data['NativeExitCode'] = $ExitCode
    throw $failure
}
function Invoke-Checked([scriptblock]$Action) {
    & $Action
    if ($LASTEXITCODE -ne 0) { Throw-NativeFailure 'Media build or verification' $LASTEXITCODE }
}
try {
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
    throw 'This APK delivery script is for the authorized Windows local build host.'
}
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$project = Join-Path $repoRoot 'apps/media'
if (-not $Output) { $Output = Join-Path $project 'evidence/local/windows' }
New-Item -ItemType Directory -Force -Path $Output | Out-Null
$Output = [IO.Path]::GetFullPath($Output)
$startedAt = (Get-Date).ToUniversalTime().ToString('o')
$runId = (Get-Date).ToUniversalTime().ToString('yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N')
$reportPath = Join-Path $Output 'apk-report.json'
# Invalidate the previous success before any prerequisite can fail. Keep its
# evidence available, but never leave it looking like this invocation succeeded.
if (Test-Path -LiteralPath $reportPath) {
    Move-Item -LiteralPath $reportPath -Destination (Join-Path $Output "apk-report.previous-$runId.json")
}
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }
if (-not $sdk -or -not (Test-Path $sdk)) { throw 'Set ANDROID_SDK_ROOT and install Android SDK 36 / Build Tools.' }
if (-not (Get-Command $Gradle -ErrorAction SilentlyContinue)) { throw 'Install Gradle 8.13 or set GRADLE_BIN; no automatic toolchain upgrade.' }
$gradleVersion = (& $Gradle --version | Out-String)
if ($LASTEXITCODE -ne 0) { Throw-NativeFailure 'Gradle version check' $LASTEXITCODE }
if ($gradleVersion -notmatch 'Gradle 8\.13\b') { throw 'Gradle 8.13 is required (same version as standalone Search).' }
$variantTask = (Get-Culture).TextInfo.ToTitleCase($Variant)
$unitTestTask = "test${variantTask}UnitTest"
Invoke-Checked { & $Python (Join-Path $project 'tools/verify_boundary.py') --root $repoRoot }
Invoke-Checked { & $Python -m unittest discover -s (Join-Path $project 'tools') -p 'test_*.py' -v }
Push-Location $project
try {
    $fixtureArgs = @()
    if ($FixtureBaseUrl) { $fixtureArgs += "-PmediaFixtureBaseUrl=$FixtureBaseUrl" }
    Invoke-Checked { & $Gradle ":app:$unitTestTask" ":app:lint$variantTask" ":app:assemble$variantTask" '--no-daemon' @fixtureArgs }
    if ($DeviceTests) {
        Invoke-Checked { & $Gradle ':app:connectedDebugAndroidTest' '--no-daemon' }
    }
} finally { Pop-Location }
$testResultDirectory = Join-Path $project "app/build/test-results/$unitTestTask"
$testFiles = @(Get-ChildItem -LiteralPath $testResultDirectory -Filter 'TEST-*.xml' -File)
if ($testFiles.Count -eq 0) { throw "No JUnit XML results for $unitTestTask." }
$testEvidence = Join-Path $Output "unit-tests-$Variant-$runId"
New-Item -ItemType Directory -Path $testEvidence | Out-Null
$testCounts = [ordered]@{ tests = 0; failures = 0; errors = 0; skipped = 0 }
$fixtureCases = @(
    @{ class = 'dev.omniflow.omniflow.MediaAdaptiveRobolectricTest'; name = 'selectedHlsAndDashResourcesRemainReadableWithoutUpstream' },
    @{ class = 'dev.omniflow.omniflow.MediaMp4ExtractorRobolectricTest'; name = 'headAndTailMetadataSupportExtractionAndOfflineSeek' },
    @{ class = 'dev.omniflow.omniflow.MediaAdaptiveSelectionTest'; name = 'actualHelperFreezesChosenHlsVideoAndChineseAudioAndKeepsEarlierRequestImmutable' },
    @{ class = 'dev.omniflow.omniflow.MediaAdaptiveSelectionTest'; name = 'actualHelperFreezesDashAudioAndVideoWithoutBroadeningToAllTracks' },
    @{ class = 'dev.omniflow.omniflow.MediaAdaptiveExportTest'; name = 'savedHlsAndDashBecomeCompleteMp4WithoutNetworkOrCodecs' },
    @{ class = 'dev.omniflow.omniflow.MediaAes128ExportTest'; name = 'savedAes128DefaultIvAndRotationBecomeCompleteMp4WithoutNetworkOrCodecs' },
    @{ class = 'dev.omniflow.omniflow.MediaAes128ExportTest'; name = 'missingInvalidKeysAndMissingEncryptedSegmentsNeverCompleteOfflineExport' },
    @{ class = 'dev.omniflow.omniflow.MediaAes128DownloadTest'; name = 'productionManagerSavesAes128ThenPreparesAndExportsItsPrivateCacheWithoutHttp' },
    @{ class = 'dev.omniflow.omniflow.MediaAutoCacheTest'; name = 'sharedCacheCompletesAfterForegroundSourceClosesAndDuplicateStartDoesNotRedownload' },
    @{ class = 'dev.omniflow.omniflow.MediaAutoCacheTest'; name = 'partiallyPlayedHlsSegmentWithoutRangeResumesOnlyWithUnchangedStrongValidator' },
    @{ class = 'dev.omniflow.omniflow.MediaAutoCacheTest'; name = 'lowSpaceDoesNotPreventImmediateCompatibleStreaming' },
    @{ class = 'dev.omniflow.media.MediaUnifiedPlaybackCacheTest'; name = 'actualPlayingStartsCompleteCacheAndControllerPauseStillReachesCompletion' }
)
$allCases = @()
foreach ($testFile in $testFiles) {
    [xml]$results = Get-Content -LiteralPath $testFile.FullName -Raw
    # PowerShell's XML adapter maps .Name to a "name" attribute when present.
    if ($results.DocumentElement.get_LocalName() -ne 'testsuite') { throw "Unexpected JUnit document: $($testFile.Name)" }
    foreach ($key in @('tests', 'failures', 'errors', 'skipped')) {
        $testCounts[$key] += [int]$results.DocumentElement.GetAttribute($key)
    }
    $allCases += @($results.SelectNodes('/testsuite/testcase'))
    Copy-Item -LiteralPath $testFile.FullName -Destination (Join-Path $testEvidence $testFile.Name)
}
if ($testCounts.tests -eq 0 -or $testCounts.failures -gt 0 -or $testCounts.errors -gt 0) {
    throw "JUnit results do not establish a passing $unitTestTask run."
}
$fixtureCoverage = foreach ($expected in $fixtureCases) {
    $cases = @($allCases | Where-Object {
        $_.GetAttribute('classname') -eq $expected.class -and $_.GetAttribute('name') -eq $expected.name
    })
    $status = if ($cases.Count -ne 1) { 'missing-or-ambiguous' }
        elseif ($cases[0].SelectSingleNode('skipped')) { 'skipped' }
        elseif ($cases[0].SelectSingleNode('failure|error')) { 'failed' }
        else { 'passed' }
    [ordered]@{ class = $expected.class; test = $expected.name; status = $status }
}
if ($FixtureBaseUrl -and @($fixtureCoverage | Where-Object { $_.status -ne 'passed' }).Count -gt 0) {
    throw 'A fixture URL was provided but the adaptive/MP4/track-selection HTTP integration tests did not all pass.'
}
$apk = Join-Path $project "app/build/outputs/apk/$Variant/app-$Variant.apk"
if (-not (Test-Path $apk)) { throw "Expected APK missing: $apk" }
$buildTools = Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } |
    Sort-Object { [version]($_.Name -replace '-.*$', '') } -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'apksigner.bat not found in Android SDK build-tools.' }
$signature = & (Join-Path $buildTools.FullName 'apksigner.bat') verify --verbose --print-certs $apk 2>&1
if ($LASTEXITCODE -ne 0) { Throw-NativeFailure 'APK signature verification' $LASTEXITCODE }
$signature | Set-Content -LiteralPath (Join-Path $Output 'signature.txt') -Encoding UTF8
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$badging = & $aapt dump badging $apk 2>&1
if ($LASTEXITCODE -ne 0) { Throw-NativeFailure 'APK package / SDK / native ABI inspection' $LASTEXITCODE }
$badging | Set-Content -LiteralPath (Join-Path $Output 'apk-badging.txt') -Encoding UTF8
if (($badging | Out-String) -notmatch "package: name='dev.omniflow.media'") { throw 'Wrong application identity in APK.' }
$actualPackage = ($badging | Select-String "^package:").ToString()
$versionCodeMatch = [regex]::Match($actualPackage, "(?:^|\s)versionCode='([0-9]+)'")
$versionNameMatch = [regex]::Match($actualPackage, "(?:^|\s)versionName='([^']+)'")
if (-not $versionCodeMatch.Success -or -not $versionNameMatch.Success) { throw 'Cannot read actual APK version.' }
$actualVersionCode = [int]$versionCodeMatch.Groups[1].Value
$actualVersionName = $versionNameMatch.Groups[1].Value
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
    unitTests = [ordered]@{ task = ":app:$unitTestTask"; counts = $testCounts; evidence = $testEvidence }
    networkFixtureCoverage = @($fixtureCoverage)
    startedAt = $startedAt
    builtAt = (Get-Date).ToUniversalTime().ToString('o')
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $reportPath -Encoding UTF8
Write-Host "Verified $Variant APK: $apk"
Write-Host "SHA-256: $sha"
Write-Host "Evidence: $Output"
if ($Variant -eq 'debug') { Write-Host 'Diagnostic Debug APK; do not use this for optimized startup/size comparisons.' }
} catch {
    Write-Error -ErrorRecord $_ -ErrorAction Continue
    if ($_.Exception.Data.Contains('NativeExitCode')) { exit [int]$_.Exception.Data['NativeExitCode'] }
    exit 1
}
