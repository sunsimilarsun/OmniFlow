[CmdletBinding()]
param(
    [string]$Gradle = "gradle.bat",
    [string]$AndroidSdk = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }),
    [string]$Output = "",
    [string]$RobolectricSdkDir = "",
    [ValidateRange(1, 8)][int]$MaxWorkers = 1,
    [switch]$Offline,
    [switch]$IncludeDebug
)

# Browser-only local build. Never invokes git push, PRs, GitHub Actions, or installs an APK.
$ErrorActionPreference = "Stop"
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
    throw "Browser APK builds are authorized on Windows only. No Gradle task was started."
}
$AppRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot ".."))
$RepoRoot = [IO.Path]::GetFullPath((Join-Path $AppRoot "../.."))
if (-not $Output) { $Output = Join-Path $AppRoot ("build/delivery/" + (Get-Date -Format "yyyyMMdd-HHmmss")) }
$Output = [IO.Path]::GetFullPath($Output)
if (Test-Path $Output) { throw "Use a new output directory so earlier evidence is preserved: $Output" }
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Report = [ordered]@{
    status = "BLOCKED"; startedUtc = [DateTime]::UtcNow.ToString("o")
    gitSha = $null; sourceFingerprint = $null; commands = @(); artifacts = @()
    sourceFingerprintAfter = $null; gitStatus = @(); tests = @(); lint = @()
    githubActions = "NOT_INVOKED"; installation = "NOT_RUN"; deviceAcceptance = "NOT_RUN"
    signing = "Local Android debug certificate for benchmark/debug; not production signing"
}

function Save-Report {
    # Windows PowerShell 5.1's -Encoding UTF8 adds a BOM; write portable JSON explicitly.
    $Json = $Report | ConvertTo-Json -Depth 8
    [IO.File]::WriteAllText((Join-Path $Output "build-result.json"), $Json, (New-Object Text.UTF8Encoding $false))
}

function Invoke-Checked([string]$Executable, [string[]]$Arguments, [string]$LogName) {
    $LogPath = Join-Path $Output $LogName
    & $Executable @Arguments 2>&1 | Tee-Object -FilePath $LogPath | Out-Host
    $Code = $LASTEXITCODE
    $Report.commands += @{ executable = $Executable; arguments = $Arguments; exitCode = $Code; log = $LogName }
    if ($Code -ne 0) { throw "Command failed ($Code). See $LogName. No successful build is claimed." }
}

function Source-Fingerprint {
    $Files = @(Get-ChildItem $AppRoot -Recurse -File | Where-Object {
        $_.FullName -notmatch '[\\/](build|\.gradle|\.kotlin|__pycache__|validation)[\\/]' -and
        $_.Name -ne 'local.properties'
    })
    # The standalone app compiles only its own source tree; concurrent legacy/Media edits are not build inputs.
    $Rows = @($Files | Sort-Object FullName -Unique | ForEach-Object {
        $_.FullName.Substring($RepoRoot.Length).Replace('\','/') + ':' + (Get-FileHash -Algorithm SHA256 $_.FullName).Hash
    })
    $Bytes = [Text.Encoding]::UTF8.GetBytes(($Rows -join "`n"))
    $Sha = [Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($Sha.ComputeHash($Bytes))).Replace('-','').ToLowerInvariant() }
    finally { $Sha.Dispose() }
}

try {
    if (-not (Test-Path (Join-Path $AppRoot "settings.gradle.kts"))) { throw "A complete Browser checkout is required." }
    if (-not $AndroidSdk -or -not (Test-Path (Join-Path $AndroidSdk "platforms/android-36/android.jar"))) {
        throw "Android SDK API 36 is required; pass -AndroidSdk or set ANDROID_SDK_ROOT."
    }
    $GradleCommand = Get-Command $Gradle -ErrorAction SilentlyContinue
    if (-not $GradleCommand) { throw "Gradle 8.13 is required; pass the full path to gradle.bat with -Gradle." }
    $JavaCommand = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin/java.exe" } else { (Get-Command java.exe).Source }
    $JavaVersion = (& $JavaCommand -version 2>&1 | Out-String)
    if ($LASTEXITCODE -ne 0 -or $JavaVersion -notmatch 'version "(?:1\.)?(\d+)' -or [int]$Matches[1] -lt 17) {
        throw "JDK 17 or newer must be available; the Kotlin build uses a JDK 17 toolchain."
    }
    $BuildTools = Get-ChildItem (Join-Path $AndroidSdk "build-tools") -Directory | Where-Object {
        $_.Name -match '^\d+\.\d+\.\d+$'
    } | Sort-Object { [Version]$_.Name } -Descending | Select-Object -First 1
    if (-not $BuildTools) { throw "Android SDK build-tools (aapt2 and apksigner) are required." }
    $Aapt2 = Join-Path $BuildTools.FullName "aapt2.exe"
    $ApkSigner = Join-Path $BuildTools.FullName "apksigner.bat"
    if (-not (Test-Path $Aapt2) -or -not (Test-Path $ApkSigner)) { throw "aapt2/apksigner missing from the chosen build-tools." }
    $env:ANDROID_SDK_ROOT = $AndroidSdk
    $Report.gitSha = (& git -C $RepoRoot rev-parse HEAD | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw "Cannot identify the Git revision." }
    $Report.gitStatus = @(& git -C $RepoRoot status --porcelain -- apps/browser)
    $Report.sourceFingerprint = Source-Fingerprint
    $Report.status = "RUNNING"
    Save-Report
    Invoke-Checked $GradleCommand.Source @('--version') 'gradle-version.log'
    $GradleVersionText = Get-Content (Join-Path $Output 'gradle-version.log') -Raw
    if ($GradleVersionText -notmatch '(?m)^Gradle 8\.13\s*$') { throw "This checkout requires Gradle 8.13; build was not attempted." }
    $Tasks = @('-p', $AppRoot, ':app:testBenchmarkUnitTest', ':app:lintBenchmark', ':app:assembleBenchmark')
    if ($IncludeDebug) { $Tasks += @(':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug') }
    $Tasks += @('--no-daemon', "--max-workers=$MaxWorkers")
    if ($Offline) { $Tasks += '--offline' }
    if ($RobolectricSdkDir) {
        if (-not (Test-Path -LiteralPath $RobolectricSdkDir -PathType Container)) { throw 'Robolectric SDK directory does not exist.' }
        $Tasks += "-PbrowserRobolectricSdkDir=$([IO.Path]::GetFullPath($RobolectricSdkDir))"
    }
    Invoke-Checked $GradleCommand.Source $Tasks 'gradle-browser.log'
    $Report.sourceFingerprintAfter = Source-Fingerprint
    if ($Report.sourceFingerprintAfter -ne $Report.sourceFingerprint) { throw "Build inputs changed during validation; APKs are not accepted as evidence for one snapshot." }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $Variants = @('benchmark')
    if ($IncludeDebug) { $Variants += 'debug' }
    foreach ($Variant in $Variants) {
        $CapitalVariant = (Get-Culture).TextInfo.ToTitleCase($Variant)
        $TestPath = Join-Path $AppRoot "app/build/test-results/test${CapitalVariant}UnitTest"
        $TestFiles = @(Get-ChildItem -LiteralPath $TestPath -Filter 'TEST-*.xml')
        if (-not $TestFiles.Count) { throw "No JUnit reports found for $Variant." }
        $TestSummary = @{ variant = $Variant; tests = 0; failures = 0; errors = 0; skipped = 0 }
        foreach ($TestFile in $TestFiles) {
            [xml]$TestXml = Get-Content -LiteralPath $TestFile.FullName -Raw
            foreach ($Metric in @('tests','failures','errors','skipped')) { $TestSummary[$Metric] += [int]$TestXml.testsuite.$Metric }
        }
        $Report.tests += $TestSummary
        if ($TestSummary.tests -le 0 -or $TestSummary.failures -or $TestSummary.errors -or $TestSummary.skipped) {
            throw "JUnit must execute without failures, errors or skipped tests: $Variant."
        }
        $TestOutput = New-Item -ItemType Directory -Path (Join-Path $Output "junit-$Variant")
        $TestFiles | Copy-Item -Destination $TestOutput.FullName
        $LintPath = Join-Path $AppRoot "app/build/reports/lint-results-$Variant.xml"
        [xml]$LintXml = Get-Content -LiteralPath $LintPath -Raw
        $Errors = @($LintXml.issues.issue | Where-Object { $_.severity -in @('Error', 'Fatal') }).Count
        $Warnings = @($LintXml.issues.issue | Where-Object severity -eq 'Warning').Count
        $Report.lint += @{ variant = $Variant; errors = $Errors; warnings = $Warnings }
        Copy-Item -LiteralPath $LintPath -Destination $Output
        if ($Errors -or $Warnings) { throw "Lint must complete with zero errors and warnings: $Variant." }
        $Apk = Join-Path $AppRoot ("app/build/outputs/apk/$Variant/app-$Variant.apk")
        if (-not (Test-Path $Apk)) { throw "Expected APK was not produced: $Variant" }
        Invoke-Checked $Aapt2 @('dump','badging',$Apk) ("identity-$Variant.log")
        $Identity = Get-Content (Join-Path $Output "identity-$Variant.log") -Raw
        if ($Identity -notmatch "package: name='dev\.omniflow\.browser' versionCode='([^']+)' versionName='([^']+)'") {
            throw "APK applicationId/version cannot be verified as OmniFlow Browser."
        }
        $VersionCode = $Matches[1]; $VersionName = $Matches[2]
        Invoke-Checked $ApkSigner @('verify','--verbose','--print-certs',$Apk) ("signature-$Variant.log")
        $Signature = Get-Content (Join-Path $Output "signature-$Variant.log") -Raw
        if ($Signature -notmatch 'Verified using v2 scheme.*true') { throw "APK v2 signature was not verified." }
        $Archive = [IO.Compression.ZipFile]::OpenRead($Apk)
        try {
            # Inspect every file in an ABI directory, not only names ending in .so.
            $NativeEntries = @($Archive.Entries | Where-Object {
                $_.FullName -match '^lib/[^/]+/.+' -and -not $_.FullName.EndsWith('/')
            } | ForEach-Object { $_.FullName })
            if (@($NativeEntries | Where-Object { $_ -notmatch '^lib/arm64-v8a/' }).Count -ne 0) {
                throw "APK contains a non-ARM64 native library."
            }
        } finally { $Archive.Dispose() }
        $Name = "OmniFlow-Browser-$VersionName-$VersionCode-$Variant.apk"
        $DeliveryApk = Join-Path $Output $Name
        Copy-Item -LiteralPath $Apk -Destination $DeliveryApk
        $Digest = (Get-FileHash -Algorithm SHA256 $DeliveryApk).Hash.ToLowerInvariant()
        "$Digest  $Name" | Set-Content -Encoding ASCII (Join-Path $Output "$Name.sha256")
        $Cert = [regex]::Match($Signature, 'Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]+)').Groups[1].Value
        if ($Cert -notmatch '^[0-9a-fA-F]{64}$') { throw 'Certificate SHA-256 could not be read from apksigner evidence.' }
        $Report.artifacts += @{
            path = $DeliveryApk; applicationId = 'dev.omniflow.browser'; versionName = $VersionName
            versionCode = $VersionCode; variant = $Variant; bytes = (Get-Item $DeliveryApk).Length
            sha256 = $Digest; certificateSha256 = $Cert
            nativePackaging = $(if ($NativeEntries.Count) { 'arm64-v8a only' } else { 'No packaged native libraries; WebView is supplied by Android' })
            signatureV2 = 'VERIFIED'; deviceInstallation = 'NOT_RUN'
        }
    }
    $Report.status = 'LOCAL_WINDOWS_BUILD_PASS'
    $Report.completedUtc = [DateTime]::UtcNow.ToString('o')
    Save-Report
    Write-Host "Windows Browser build and signature checks completed: $Output"
} catch {
    $Report.status = if ($Report.status -eq 'BLOCKED') { 'BLOCKED' } else { 'FAILED' }
    $Report.reason = $_.Exception.Message
    Save-Report
    throw
}
