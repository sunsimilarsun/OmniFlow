param(
  [string]$Output = '',
  [ValidateSet('Release', 'Debug')][string]$BuildMode = 'Release',
  [ValidateSet('local-test', 'production')][string]$SigningPurpose = 'local-test',
  [string]$Python = 'python',
  [string]$Flutter = 'flutter',
  [string]$AndroidSdk = $env:ANDROID_HOME,
  [string]$BuildToolsVersion = '35.0.0',
  [string]$TestKeystore = '',
  [string]$BrowserZip = ''
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Output) { $Output = Join-Path $root 'build/core-only' }
if (-not (Get-Command $Flutter -ErrorAction SilentlyContinue)) { throw 'Flutter SDK unavailable; Core-only Android build NOT_RUN' }
if (-not (Get-Command $Python -ErrorAction SilentlyContinue)) { throw 'Python 3 is required' }
if ($SigningPurpose -eq 'production') {
  foreach ($name in @('OMNIFLOW_RELEASE_KEYSTORE', 'OMNIFLOW_RELEASE_KEY_ALIAS', 'OMNIFLOW_RELEASE_STORE_PASSWORD', 'OMNIFLOW_RELEASE_KEY_PASSWORD')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) { throw "Missing production signing environment variable: $name" }
  }
  if ([IO.Path]::GetFileName($env:OMNIFLOW_RELEASE_KEYSTORE) -eq 'debug.keystore') { throw 'Use local-test signing purpose for the Android debug identity' }
  if (-not (Test-Path -LiteralPath $env:OMNIFLOW_RELEASE_KEYSTORE -PathType Leaf)) { throw 'Production keystore file is missing' }
} else {
  if (-not $TestKeystore -and $env:ANDROID_USER_HOME) { $TestKeystore = Join-Path $env:ANDROID_USER_HOME 'debug.keystore' }
  if (-not $TestKeystore -or -not (Test-Path -LiteralPath $TestKeystore -PathType Leaf)) { throw 'Pass the existing Android debug TestKeystore; do not create a new identity for a signed Browser ZIP' }
}
if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (-not $AndroidSdk) { throw 'Android SDK path is required' }
$aapt = Join-Path $AndroidSdk "build-tools/$BuildToolsVersion/aapt.exe"
$apksigner = Join-Path $AndroidSdk "build-tools/$BuildToolsVersion/apksigner.bat"
if ($BuildMode -eq 'Release' -and (-not (Test-Path -LiteralPath $aapt) -or -not (Test-Path -LiteralPath $apksigner))) { throw 'Android Build Tools required for actual APK verification' }
if ($BrowserZip -and -not (Test-Path -LiteralPath $BrowserZip -PathType Leaf)) { throw 'Browser ZIP is missing' }
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Core build step failed (exit $LASTEXITCODE)" }
}
Invoke-Checked { & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_module_capability_contract.py' }
Invoke-Checked { & $Python (Join-Path $root 'tools/stage_core_profile.py') --root $root --output $Output --flutter $Flutter --release-signing $SigningPurpose }
$Output = (Resolve-Path -LiteralPath $Output).Path
$priorTestKey = $env:OMNIFLOW_TEST_KEYSTORE
if ($SigningPurpose -eq 'local-test') { $env:OMNIFLOW_TEST_KEYSTORE = [IO.Path]::GetFullPath($TestKeystore) }
Push-Location $Output
try {
  Invoke-Checked { & $Flutter pub get }
  Invoke-Checked { & $Flutter analyze --no-fatal-infos lib }
  if ($BuildMode -eq 'Release') {
    Invoke-Checked { & $Flutter build apk --release --target lib/main_core.dart --target-platform android-arm64 --split-debug-info (Join-Path $Output 'symbols') }
  } else {
    Invoke-Checked { & $Flutter build apk --debug --target lib/main_core.dart --target-platform android-arm64 }
  }
} finally {
  Pop-Location
  $env:OMNIFLOW_TEST_KEYSTORE = $priorTestKey
}
if ($BuildMode -eq 'Release') {
  $apk = Join-Path $Output 'build/app/outputs/flutter-apk/app-release.apk'
  Invoke-Checked { & $Python (Join-Path $root 'tools/verify_core_release.py') --root $root --project $Output --apk $apk --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'core-release-info.json') }
  if ($BrowserZip) {
    Invoke-Checked { & $Python (Join-Path $root 'tools/verify_zip_release_pair.py') --apk $apk --module-zip $BrowserZip --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'browser-pair-info.json') --signing-purpose $SigningPurpose }
    Invoke-Checked { & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $apk --module $BrowserZip --output (Join-Path $Output 'browser-binary-info.json') }
  }
}
Write-Host "ARM64 Core $BuildMode built; signing purpose: $SigningPurpose."
Write-Host 'local-test is an optimized test APK, not a production signed release. Device acceptance NOT RUN.'
