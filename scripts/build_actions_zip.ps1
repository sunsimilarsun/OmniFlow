<#
Build an AI-independent, signed Actions ZIP for an EXISTING Core 13 APK.
Requires local Flutter/Android SDK/JDK/AGP cache; NEVER invokes GitHub Actions.
#>
param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][string]$ExpectedCoreSha256,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [switch]$RunTests,
  [switch]$UseDebugSigning
)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (Test-Path -LiteralPath $Output) { throw 'Output must be a new directory' }
foreach ($path in @($CoreApk, $D8Jar, (Join-Path $AndroidSdk 'platforms/android-36/android.jar'))) {
  if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
    throw "Required input is missing: $path"
  }
}
if ($ModuleVersion -lt 1) { throw 'ModuleVersion must be positive' }
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools unavailable' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
foreach ($path in @($aapt, $apksigner)) {
  if (-not (Test-Path -LiteralPath $path)) { throw "Tool missing: $path" }
}
function Invoke-Checked([scriptblock]$Work) {
  & $Work
  if ($LASTEXITCODE -ne 0) { throw "Build or verification failed (exit $LASTEXITCODE)" }
}
$CoreApk = (Resolve-Path -LiteralPath $CoreApk).Path
if ((Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash -ine $ExpectedCoreSha256) { throw 'Existing Core APK hash does not match pinned baseline' }
$badging = & $aapt dump badging $CoreApk
if ($LASTEXITCODE -ne 0) { throw 'Core APK badging failed' }
$match = [regex]::Match(($badging -join [Environment]::NewLine),
    "package:\s+name='dev\.omniflow\.omniflow'\s+versionCode='([0-9]+)'")
if (-not $match.Success -or [int64]$match.Groups[1].Value -lt 13) {
  throw 'Actions ZIP requires actual OmniFlow Core 13+'
}
$apkSignerText = (& $apksigner verify --print-certs $CoreApk) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0) { throw 'Core APK is not signed/verified' }
$apkDigest = [regex]::Match($apkSignerText,
  'certificate SHA-256 digest: ([0-9a-fA-F]{64})').Groups[1].Value.ToLower()
if (-not $apkDigest) { throw 'Could not determine Core signer certificate' }

if ($UseDebugSigning) {
  $keyStore = if ($env:ANDROID_USER_HOME) {
    Join-Path $env:ANDROID_USER_HOME 'debug.keystore'
  } else { Join-Path $env:USERPROFILE '.android/debug.keystore' }
  $alias = 'androiddebugkey'
  $storePassEnv = 'OMNIFLOW_ACTIONS_DEBUG_STORE'
  $keyPassEnv = 'OMNIFLOW_ACTIONS_DEBUG_KEY'
  [Environment]::SetEnvironmentVariable($storePassEnv, 'android')
  [Environment]::SetEnvironmentVariable($keyPassEnv, 'android')
} else {
  foreach ($variable in @('OMNIFLOW_RELEASE_KEYSTORE','OMNIFLOW_RELEASE_KEY_ALIAS',
      'OMNIFLOW_RELEASE_STORE_PASSWORD','OMNIFLOW_RELEASE_KEY_PASSWORD')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($variable))) {
      throw "Missing production signing variable: $variable"
    }
  }
  $keyStore = $env:OMNIFLOW_RELEASE_KEYSTORE
  $alias = $env:OMNIFLOW_RELEASE_KEY_ALIAS
  $storePassEnv = 'OMNIFLOW_RELEASE_STORE_PASSWORD'
  $keyPassEnv = 'OMNIFLOW_RELEASE_KEY_PASSWORD'
  if ([IO.Path]::GetFileName($keyStore) -eq 'debug.keystore') {
    throw 'Production ZIP cannot use debug.keystore'
  }
}
if (-not (Test-Path -LiteralPath $keyStore -PathType Leaf)) {
  throw 'Signing keystore not found'
}

New-Item -ItemType Directory -Path $Output | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
$staged = Join-Path $Output 'actions-build'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module actions --output $staged
}

# Old ActionBridge is a Flutter-only bridge: it must NOT enter the signed ZIP.
$featureSource = Join-Path $staged 'android/feature/src/main/kotlin'
if (Test-Path -LiteralPath $featureSource) {
  if (-not ([IO.Path]::GetFullPath($featureSource).StartsWith([IO.Path]::GetFullPath($staged) + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase))) { throw 'Unsafe feature source path' }
  Remove-Item -LiteralPath $featureSource -Recurse -Force
}
$ownSource = Join-Path $featureSource 'dev/omniflow/actions'
$entrySource = Join-Path $featureSource 'dev/omniflow/modules'
New-Item -ItemType Directory -Force $ownSource, $entrySource | Out-Null
Get-ChildItem (Join-Path $root 'native/android/actions_zip') -Filter '*.kt' -File |
  Where-Object { $_.Name -ne 'HostedModuleEntry.kt' } |
  ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $ownSource }
Copy-Item -LiteralPath (Join-Path $root 'native/android/actions_zip/HostedModuleEntry.kt') -Destination $entrySource
$featureGradle = Join-Path $staged 'android/feature/build.gradle.kts'
if ($RunTests) {
  Add-Content -LiteralPath $featureGradle -Value @'
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  $testTarget = Join-Path $staged 'android/feature/src/test/kotlin/dev/omniflow/actions'
  New-Item -ItemType Directory -Force $testTarget | Out-Null
  Copy-Item (Join-Path $root 'native/android/actions_zip/test/*.kt') $testTarget
}
Push-Location $staged
try { Invoke-Checked { flutter pub get } }
finally { Pop-Location }
Push-Location (Join-Path $staged 'android')
try {
  if ($RunTests) { Invoke-Checked { .\gradlew.bat ':feature:testDebugUnitTest' '--no-daemon' } }
  Invoke-Checked { .\gradlew.bat ':feature:assembleDebug' ':core:assembleDebug' '--no-daemon' }
} finally { Pop-Location }

$artifact = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifact | Out-Null
$zip = Join-Path $artifact "OmniFlow-Actions-v$ModuleVersion.zip"
$packageArgs = @(
  (Join-Path $root 'tools/package_actions_zip.py'),
  '--feature', (Join-Path $staged 'build/feature/outputs/aar/feature-debug.aar'),
  '--core', (Join-Path $staged 'build/core/outputs/aar/core-debug.aar'),
  '--android-jar', (Join-Path $AndroidSdk 'platforms/android-36/android.jar'),
  '--d8', $D8Jar, '--output', $zip, '--version', $ModuleVersion
)
Invoke-Checked { & $Python @packageArgs }
Invoke-Checked {
  & jarsigner -keystore $keyStore -storepass:env $storePassEnv -keypass:env $keyPassEnv -sigalg SHA256withRSA -digestalg SHA-256 $zip $alias
}
$verify = (& jarsigner -verify -verbose $zip) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0 -or $verify -notmatch 'jar verified\.' -or
    $verify -match 'unsigned entries') { throw 'Signed ZIP payload verification failed' }
$certificate = (& keytool -printcert -jarfile $zip) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0) { throw 'Signed ZIP certificate could not be inspected' }
$zipDigest = [regex]::Match($certificate,
    'SHA256:\s*((?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2})').Groups[1].Value.Replace(':','').ToLower()
if (-not $zipDigest -or $zipDigest -ne $apkDigest) {
  throw 'SIGNED_ZIP_REJECTED: ZIP and Core have different certificates'
}
$abiArgs = @(
  (Join-Path $root 'tools/verify_zip_binary_compatibility.py'),
  '--core', $CoreApk, '--module', $zip, '--output',
  (Join-Path $Output 'actions-abi-evidence.json')
)
Invoke-Checked { & $Python @abiArgs }
$sha = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLower()
"$sha  $([IO.Path]::GetFileName($zip))" |
  Set-Content -LiteralPath ($zip + '.sha256') -Encoding UTF8
$gitSha = (& git -C $root rev-parse HEAD 2>$null) -join ''
$summary = [ordered]@{
  module = 'actions'; version = $ModuleVersion; minCoreVersionCode = 13
  coreApk = $CoreApk; coreVersionCode = [int64]$match.Groups[1].Value
  coreApkSha256 = $ExpectedCoreSha256.ToLowerInvariant()
  signerSha256 = $zipDigest; zipSha256 = $sha; sourceCommit = $gitSha
  coreCompatibility = 'static checker passed; device ART NOT RUN'
  githubActions = 'NOT_RUN'; androidDevice = 'NOT_RUN'
  signingPurpose = $(if ($UseDebugSigning) { 'local-test' } else { 'production' })
}
$summary | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $Output 'build-info.json') -Encoding UTF8
Write-Host "Signed Actions ZIP: $zip"
Write-Host 'Matched Core signing identity; real-device test still required.'
