param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][string]$D8Jar,
  [Parameter(Mandatory)][string]$ExpectedCoreApkSha256,
  [ValidateSet('local-test', 'production')][string]$SigningPurpose = 'local-test',
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# Media ZIP is an optional same-certificate JAR, NOT a separately installed APK.
# A failed resource/ART readiness gate must never be masked by an AAR/DEX check.
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$baseline = '8a1781ce74066f1f2d061462d41196d21b39eaa6'
$required = @('OMNIFLOW_RELEASE_KEYSTORE', 'OMNIFLOW_RELEASE_KEY_ALIAS',
  'OMNIFLOW_RELEASE_STORE_PASSWORD', 'OMNIFLOW_RELEASE_KEY_PASSWORD')
foreach ($name in $required) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
    throw "Missing signing environment variable: $name"
  }
}
if (-not (Test-Path -LiteralPath $env:OMNIFLOW_RELEASE_KEYSTORE -PathType Leaf)) {
  throw 'Signing keystore not found'
}
if ($SigningPurpose -eq 'production' -and
    [IO.Path]::GetFileName($env:OMNIFLOW_RELEASE_KEYSTORE) -eq 'debug.keystore') {
  throw 'Production Media ZIP cannot use Android debug.keystore'
}
if ($ModuleVersion -lt 1) { throw 'Media ZIP version must be positive' }
if ($ExpectedCoreApkSha256 -cnotmatch '^[0-9A-Fa-f]{64}$') {
  throw 'Explicit expected Core APK SHA256 is required'
}
if (-not (Test-Path -LiteralPath $CoreApk -PathType Leaf)) { throw 'Core 13 APK not found' }
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 compiler not found' }
$androidJar = Join-Path $AndroidSdk 'platforms/android-36/android.jar'
if (-not (Test-Path -LiteralPath $androidJar -PathType Leaf)) { throw 'Android SDK 36 missing' }
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
$actualSha = (Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actualSha -ne $ExpectedCoreApkSha256.ToLowerInvariant()) {
  throw 'Core APK bytes differ from the explicitly pinned Core 13 build'
}

function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Media ZIP build/validation refused (exit $LASTEXITCODE)" }
}

# Git must contain the fixed baseline, and every Core-owned file must match it.
# This is a source gate, not a substitute for the pinned APK SHA above.
Push-Location $root
try {
  Invoke-Checked { & git cat-file -e ($baseline + '^{commit}') }
  $headBase = (& git merge-base HEAD $baseline)
  if ($LASTEXITCODE -ne 0 -or $headBase.Trim() -ne $baseline) {
    throw 'Media working tree is not descended from Core 13'
  }
  $branchName = '' + (& git branch --show-current)
  if ($branchName) { $branchName = $branchName.Trim() }
  $headSha = & git rev-parse HEAD
  $featureSha = & git rev-parse refs/remotes/origin/feature/media-zip-v1-20261029
  if ($LASTEXITCODE -ne 0 -or
      ($branchName -ne 'feature/media-zip-v1-20261029' -and
       -not ([string]::IsNullOrEmpty($branchName) -and $headSha -eq $featureSha))) {
    throw 'Must build Media ZIP from its independent feature branch'
  }
  $dirty = @(& git status --porcelain --untracked-files=all -- native/android modules lib)
  if ($LASTEXITCODE -ne 0 -or $dirty.Count -gt 0) {
    throw 'Uncommitted native/Flutter/manifest changes are not accepted for signed Media ZIP release'
  }
  $names = @(& git diff --name-only $baseline HEAD -- native/android modules scripts tools lib)
  if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect modifications since Core 13' }
  # The Core ownership map is immutable in this branch. A source change to it
  # needs review by M00, not an unreviewed Media ZIP release.
  $owners = Get-Content -LiteralPath (Join-Path $root 'modules/source_owners.json') -Raw -Encoding UTF8 |
    ConvertFrom-Json
  foreach ($path in $names) {
    $normalized = $path.Replace('\', '/')
    $property = $owners.sources.PSObject.Properties[$normalized]
    if ($null -ne $property -and $property.Value -ne 'media') {
      throw "Changed non-Media owned source since Core 13: $normalized"
    }
    if ($normalized -eq 'modules/source_owners.json' -or
        $normalized.StartsWith('modules/proguard/') -or
        $normalized.StartsWith('modules/android_manifests/')) {
      throw "Shared Core/Manifest contract changed without M00: $normalized"
    }
  }
}
finally { Pop-Location }

$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
if ($RunTests) {
  foreach ($pattern in @('test_media_zip_host_boundary.py',
                         'test_package_media_zip.py',
                         'test_verify_media_zip_release_pair.py',
                         'test_verify_media_release_aar.py')) {
    Invoke-Checked { & $Python -m unittest discover -s (Join-Path $root 'tools') -p $pattern -v }
  }
}

# Reuse the existing isolated Release AAR builder; no duplicate Media engine.
Invoke-Checked {
  & (Join-Path $root 'scripts/build_media_release_candidate.ps1') -Output $Output -Python $Python -FlutterSdk $FlutterSdk
}
$project = Join-Path $Output 'media-project'
$featureGradle = Join-Path $project 'android/feature/build.gradle.kts'
if (-not (Test-Path -LiteralPath $featureGradle -PathType Leaf)) {
  throw 'Media feature release Gradle project missing'
}
# Transform the same resolved releaseRuntimeClasspath used by Media AAR.
# Never mix in the Core/Flutter/Kotlin runtime or duplicate Media engines.
Add-Content -LiteralPath $featureGradle -Encoding UTF8 -Value @'
tasks.register<Copy>("exportZipRuntime") {
    from(configurations.getByName("releaseRuntimeClasspath").incoming.artifactView {
        componentFilter { id -> id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
            id.group in listOf("androidx.media3", "com.google.guava",
                "com.google.code.findbugs", "com.google.errorprone", "com.squareup.okhttp3", "com.squareup.okio")
        }
    }.files)
    into(layout.buildDirectory.dir("zip-runtime"))
}
'@
Push-Location (Join-Path $project 'android')
try { Invoke-Checked { & .\gradlew.bat ':feature:exportZipRuntime' '--no-daemon' } }
finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
$mediaAar = Join-Path $artifacts 'OmniFlow-Media-release.aar'
$coreAar = Join-Path $artifacts 'OmniFlow-Core-release.aar'
$zip = Join-Path $artifacts ('OmniFlow-Media-v' + $ModuleVersion + '-candidate.zip')
$dependencies = Join-Path $project 'build/feature/zip-runtime'
Invoke-Checked { & $Python (Join-Path $root 'tools/extract_media_zip_runtime.py') $dependencies }
Invoke-Checked {
  & $Python (Join-Path $root 'tools/package_media_zip.py') --feature $mediaAar --core $coreAar --dependencies $dependencies --android-jar $androidJar --d8 $D8Jar --output $zip --version $ModuleVersion
}

# Passwords stay in env variables, not command-line args or committed logs.
Invoke-Checked {
  & jarsigner -keystore $env:OMNIFLOW_RELEASE_KEYSTORE -storepass:env OMNIFLOW_RELEASE_STORE_PASSWORD -keypass:env OMNIFLOW_RELEASE_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_RELEASE_KEY_ALIAS
}
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools unavailable' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_media_zip_release_pair.py') --apk $CoreApk --module-zip $zip --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'media-pair-info.json') --signing-purpose $SigningPurpose
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $CoreApk --module $zip --output (Join-Path $Output 'media-binary-info.json')
}
((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' +
    [IO.Path]::GetFileName($zip)) | Set-Content -LiteralPath ($zip + '.sha256') -Encoding UTF8
Write-Host "Signed Media ZIP static candidate: $zip"
Write-Host 'DO NOT INSTALL AS RELEASE: Android Media3 resources/hostReady, ART, service/notifications and on-device validation remain mandatory.'
