param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [switch]$RunUnitTests
)
$ErrorActionPreference = 'Stop'
$required = @(
  'OMNIFLOW_RELEASE_KEYSTORE', 'OMNIFLOW_RELEASE_KEY_ALIAS',
  'OMNIFLOW_RELEASE_STORE_PASSWORD', 'OMNIFLOW_RELEASE_KEY_PASSWORD'
)
foreach ($name in $required) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
    throw "Missing signing variable $name"
  }
}
if ([IO.Path]::GetFileName($env:OMNIFLOW_RELEASE_KEYSTORE) -eq 'debug.keystore') {
  throw 'Production Home ZIP cannot use the Android debug key'
}
if (-not (Test-Path -LiteralPath $env:OMNIFLOW_RELEASE_KEYSTORE -PathType Leaf)) {
  throw 'Release keystore is unavailable'
}
if (-not (Test-Path -LiteralPath $CoreApk -PathType Leaf)) { throw 'Core13 ARM64 Release APK is required' }
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 compiler is unavailable' }
$androidJar = Join-Path $AndroidSdk 'platforms/android-36/android.jar'
if (-not (Test-Path -LiteralPath $androidJar -PathType Leaf)) { throw 'Android SDK 36 is required' }
if ($ModuleVersion -lt 1) { throw 'Invalid Home module version' }
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory; no artifact overwrite' }

$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Step) {
  & $Step
  if ($LASTEXITCODE -ne 0) { throw "Build step failed with exit code $LASTEXITCODE" }
}
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$homeProject = Join-Path $Output 'home-project'
$log = Join-Path $Output 'home-build.log'
$buildSha = & git -C $root rev-parse HEAD
if ($LASTEXITCODE -ne 0) { throw 'Git checkout is required for source provenance' }
$expectedBase = '8a1781ce74066f1f2d061462d41196d21b39eaa6'
& git -C $root merge-base --is-ancestor $expectedBase HEAD
if ($LASTEXITCODE -ne 0) { throw 'Home ZIP must descend from the fixed Core13 baseline' }
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module home --output $homeProject
}
Push-Location $homeProject
try { Invoke-Checked { & flutter pub get } } finally { Pop-Location }

if ($RunUnitTests) {
  Invoke-Checked {
    & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_home_zip_bundle.py' -v
  }
  $featureGradle = Join-Path $homeProject 'android/feature/build.gradle.kts'
  Add-Content -LiteralPath $featureGradle -Value @'
dependencies {
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.robolectric:robolectric:4.14.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  $unit = Join-Path $homeProject 'android/feature/src/test/kotlin/dev/omniflow/omniflow'
  New-Item -ItemType Directory -Path $unit -Force | Out-Null
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/HomeContractTest.kt') -Destination $unit
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/HomeContractChecks.kt') -Destination $unit
}
Push-Location (Join-Path $homeProject 'android')
try {
  if ($RunUnitTests) {
    Invoke-Checked { & .\gradlew.bat ':feature:testDebugUnitTest' '--no-daemon' '--console=plain' *> $log }
  }
  Invoke-Checked {
    & .\gradlew.bat ':feature:assembleRelease' ':core:assembleRelease' '--no-daemon' '--console=plain' *>> $log
  }
} finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
$zip = Join-Path $artifacts 'OmniFlow-Home-Core13.zip'
$packageArgs = @(
  '--feature', (Join-Path $homeProject 'build/feature/outputs/aar/feature-release.aar'),
  '--core', (Join-Path $homeProject 'build/core/outputs/aar/core-release.aar'),
  '--android-jar', $androidJar, '--d8', $D8Jar,
  '--output', $zip, '--version', [string]$ModuleVersion
)
Invoke-Checked { & $Python (Join-Path $root 'tools/package_home_zip.py') @packageArgs }
Invoke-Checked {
  & jarsigner -keystore $env:OMNIFLOW_RELEASE_KEYSTORE -storepass:env OMNIFLOW_RELEASE_STORE_PASSWORD -keypass:env OMNIFLOW_RELEASE_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_RELEASE_KEY_ALIAS
}
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools unavailable' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$pairArgs = @(
  '--apk', $CoreApk, '--module-zip', $zip, '--aapt', $aapt,
  '--apksigner', $apksigner, '--output', (Join-Path $Output 'home-pair-verification.json')
)
Invoke-Checked { & $Python (Join-Path $root 'tools/verify_home_zip_release_pair.py') @pairArgs }
$binaryArgs = @(
  '--core', $CoreApk, '--module', $zip,
  '--output', (Join-Path $Output 'home-binary-compatibility.json')
)
Invoke-Checked { & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') @binaryArgs }
$sha = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
($sha + '  OmniFlow-Home-Core13.zip') |
  Set-Content -LiteralPath ($zip + '.sha256') -Encoding UTF8
[pscustomobject]@{
  branch = 'feature/home-zip-v1-20261029'
  sourceCommit = $buildSha
  fixedBaseline = $expectedBase
  coreApk = [IO.Path]::GetFullPath($CoreApk)
  coreApkSha256 = (Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash.ToLowerInvariant()
  homeZipSha256 = $sha
  moduleVersion = $ModuleVersion
  deviceAcceptance = 'NOT_RUN'
} | ConvertTo-Json -Depth 4 |
  Set-Content -LiteralPath (Join-Path $Output 'home-build-provenance.json') -Encoding UTF8
Write-Host "Home ZIP signed and static checks passed: $zip"
Write-Host 'Not installed, not default HOME, Widget/role/fallback device acceptance NOT RUN.'
