param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [string]$ExpectedCoreSha256 = '',
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
# No GitHub Actions, network service or modification to installed Core.
# The provided Core 13 APK and this JAR must use the same signing certificate.
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if ($ModuleVersion -lt 1) { throw 'Notes ZIP versionCode must be positive' }
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
foreach ($file in @($CoreApk, $D8Jar)) {
  if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
    throw "Required input missing: $file"
  }
}
$required = @(
  'OMNIFLOW_NOTES_KEYSTORE',
  'OMNIFLOW_NOTES_KEY_ALIAS',
  'OMNIFLOW_NOTES_STORE_PASSWORD',
  'OMNIFLOW_NOTES_KEY_PASSWORD'
)
foreach ($name in $required) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
    throw "Missing signing environment variable: $name"
  }
}
if (-not (Test-Path -LiteralPath $env:OMNIFLOW_NOTES_KEYSTORE -PathType Leaf)) {
  throw 'Signing keystore is missing'
}
if (-not (Test-Path -LiteralPath (Join-Path $AndroidSdk 'platforms/android-36/android.jar'))) {
  throw 'Android API 36 platform is missing'
}
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Command failed with exit code $LASTEXITCODE" }
}
$CoreApk = [IO.Path]::GetFullPath($CoreApk)
$D8Jar = [IO.Path]::GetFullPath($D8Jar)
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
New-Item -ItemType Directory -Force -Path $Output | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$transcript = Join-Path $Output 'notes-zip-build.log'
Start-Transcript -Path $transcript -Force -ErrorAction Stop | Out-Null
$stage = Join-Path $Output 'notes-project'
$artifacts = Join-Path $Output 'artifacts'
$validation = Join-Path $Output 'validation'
New-Item -ItemType Directory -Force $artifacts, $validation | Out-Null

Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module notes --output $stage
}
# The library Manifest references the host theme. Supply the real host definition
# during standalone AAR resource verification; ZIP packaging still emits DEX only.
$featureValues = Join-Path $stage 'android/feature/src/main/res/values'
New-Item -ItemType Directory -Force -Path $featureValues | Out-Null
[xml]$hostThemes = Get-Content -LiteralPath (Join-Path $stage 'android/app/src/main/res/values/omniflow_glass_theme.xml') -Raw
$browserTheme = $hostThemes.resources.style | Where-Object { $_.name -eq 'OmniFlowBrowserTheme' }
if (-not $browserTheme) { throw 'Host Browser theme missing' }
('<resources>' + $browserTheme.OuterXml + '</resources>') | Set-Content -LiteralPath (Join-Path $featureValues 'omniflow_host_theme.xml') -Encoding utf8
if ($RunTests) {
  Invoke-Checked {
    & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_package_notes_zip.py' -v
  }
  $sourceTests = Join-Path $stage 'android/feature/src/test/kotlin/dev/omniflow/modules'
  New-Item -ItemType Directory -Force -Path $sourceTests | Out-Null
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/NotesZipEntryTest.kt') -Destination (Join-Path $sourceTests 'NotesZipEntryTest.kt')
  Add-Content -LiteralPath (Join-Path $stage 'android/feature/build.gradle.kts') -Value @'
dependencies { testImplementation("junit:junit:4.13.2") }
'@
}
Push-Location $stage
try {
  Invoke-Checked { & flutter pub get }
} finally { Pop-Location }
Push-Location (Join-Path $stage 'android')
try {
  if ($RunTests) {
    Invoke-Checked { & .\gradlew.bat ':feature:testDebugUnitTest' '--no-daemon' '--console=plain' }
  }
  Invoke-Checked {
    & .\gradlew.bat ':feature:assembleRelease' ':core:assembleRelease' '--no-daemon' '--console=plain'
  }
} finally { Pop-Location }

$zip = Join-Path $artifacts 'OmniFlow-Notes-v1.zip'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/package_notes_zip.py') --feature (Join-Path $stage 'build/feature/outputs/aar/feature-release.aar') --core (Join-Path $stage 'build/core/outputs/aar/core-release.aar') --android-jar (Join-Path $AndroidSdk 'platforms/android-36/android.jar') --d8 $D8Jar --output $zip --version $ModuleVersion
}

# Key passwords stay in environment variables; never print, stage or commit.
Invoke-Checked {
  & jarsigner -keystore $env:OMNIFLOW_NOTES_KEYSTORE -storepass:env OMNIFLOW_NOTES_STORE_PASSWORD -keypass:env OMNIFLOW_NOTES_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_NOTES_KEY_ALIAS
}
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools missing' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$verifyArgs = @(
  (Join-Path $root 'tools/verify_notes_zip_pair.py'),
  '--core-apk', $CoreApk, '--notes-zip', $zip,
  '--aapt', $aapt, '--apksigner', $apksigner,
  '--output', (Join-Path $validation 'notes-signature-pair.json')
)
if ($ExpectedCoreSha256) {
  if ($ExpectedCoreSha256 -notmatch '^[0-9a-fA-F]{64}$') {
    throw 'ExpectedCoreSha256 must be 64 hex digits'
  }
  $verifyArgs += @('--expected-core-sha256', $ExpectedCoreSha256.ToLower())
}
Invoke-Checked { & $Python @verifyArgs }
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $CoreApk --module $zip --output (Join-Path $validation 'notes-binary-compatibility.json')
}
foreach ($file in @($zip)) {
  ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLower() +
    '  ' + [IO.Path]::GetFileName($file)) |
      Set-Content -LiteralPath ($file + '.sha256') -Encoding UTF8
}
Write-Host "Signed Notes ZIP and verification results: $Output"
Write-Host 'Artifact gates passed only if the script exited successfully.'
Write-Host 'Real Android ART/SAF/install/update/rollback tests are still REQUIRED.'
Stop-Transcript | Out-Null
