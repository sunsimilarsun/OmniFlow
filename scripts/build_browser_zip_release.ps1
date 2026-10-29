param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'

# Release signing identity is supplied by the developer, never written to Git.
# Do not accept the Android debug.keystore as a Release shortcut.
$required = @(
  'OMNIFLOW_RELEASE_KEYSTORE',
  'OMNIFLOW_RELEASE_KEY_ALIAS',
  'OMNIFLOW_RELEASE_STORE_PASSWORD',
  'OMNIFLOW_RELEASE_KEY_PASSWORD'
)
foreach ($name in $required) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
    throw "Missing release signing environment variable: $name"
  }
}
if (-not (Test-Path -LiteralPath $env:OMNIFLOW_RELEASE_KEYSTORE -PathType Leaf)) {
  throw 'Release keystore file is missing'
}
if ([IO.Path]::GetFileName($env:OMNIFLOW_RELEASE_KEYSTORE) -eq 'debug.keystore') {
  throw 'Debug keystore cannot sign a production Release'
}
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 jar is missing' }
if (-not (Test-Path -LiteralPath (Join-Path $AndroidSdk 'platforms/android-36/android.jar'))) {
  throw 'Android SDK 36 is unavailable'
}
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Release build step failed (exit $LASTEXITCODE)" }
}

New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$core = Join-Path $Output 'core-project'
$browser = Join-Path $Output 'browser-project'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_core_profile.py') --root $root --output $core
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module browser --output $browser
}

# Flutter's generated Release build signs with the debug key by default.
# Replace only the generated staging project config, never the repository Host.
Add-Content -LiteralPath (Join-Path $core 'android/app/build.gradle.kts') -Value @'
android {
    signingConfigs {
        create("omniflowRelease") {
            storeFile = file(System.getenv("OMNIFLOW_RELEASE_KEYSTORE")!!)
            storePassword = System.getenv("OMNIFLOW_RELEASE_STORE_PASSWORD")
            keyAlias = System.getenv("OMNIFLOW_RELEASE_KEY_ALIAS")
            keyPassword = System.getenv("OMNIFLOW_RELEASE_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("omniflowRelease")
        }
    }
}
'@

# Browser dependencies are bundled into its ZIP, not duplicated in Core.
Add-Content -LiteralPath (Join-Path $browser 'android/feature/build.gradle.kts') -Value @'
tasks.register<Copy>("exportZipRuntime") {
    from(configurations.getByName("releaseRuntimeClasspath").incoming.artifactView {
        componentFilter { id -> id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
            id.group in listOf("com.squareup.okhttp3", "com.squareup.okio") }
        attributes { attribute(org.gradle.api.attributes.Attribute.of("artifactType", String::class.java), "jar") }
    }.files)
    into(layout.buildDirectory.dir("zip-runtime"))
}
'@

if ($RunTests) {
  Invoke-Checked {
    & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_verify_zip_release_pair.py' -v
  }
}
foreach ($project in @($core, $browser)) {
  Push-Location $project
  try { Invoke-Checked { & flutter pub get } } finally { Pop-Location }
}
Push-Location (Join-Path $browser 'android')
try {
  Invoke-Checked {
    & .\gradlew.bat ':feature:assembleRelease' ':core:assembleRelease' ':feature:exportZipRuntime' '--no-daemon'
  }
}
finally { Pop-Location }
Push-Location $core
try {
  Invoke-Checked {
    & flutter build apk --release --target lib/main_core.dart --target-platform android-arm64
  }
}
finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
$zip = Join-Path $artifacts 'OmniFlow-Browser.zip'
$apk = Join-Path $artifacts 'OmniFlow-Core-arm64-release.apk'
$builtApk = Join-Path $core 'build/app/outputs/flutter-apk/app-release.apk'
if (-not (Test-Path -LiteralPath $builtApk -PathType Leaf)) {
  throw 'Flutter ARM64 Release APK output not found'
}
Copy-Item -LiteralPath $builtApk -Destination $apk

Invoke-Checked {
  & $Python (Join-Path $root 'tools/package_browser_zip.py') --feature (Join-Path $browser 'build/feature/outputs/aar/feature-release.aar') --core (Join-Path $browser 'build/core/outputs/aar/core-release.aar') --dependencies (Join-Path $browser 'build/feature/zip-runtime') --android-jar (Join-Path $AndroidSdk 'platforms/android-36/android.jar') --d8 $D8Jar --output $zip --version $ModuleVersion
}

# JDK accepts environment variable names, keeping passwords off arguments.
Invoke-Checked {
  & jarsigner -keystore $env:OMNIFLOW_RELEASE_KEYSTORE -storepass:env OMNIFLOW_RELEASE_STORE_PASSWORD -keypass:env OMNIFLOW_RELEASE_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_RELEASE_KEY_ALIAS
}
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools unavailable' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_release_pair.py') --apk $apk --module-zip $zip --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'release-info.json')
}
foreach ($file in @($apk, $zip)) {
  ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLower() + '  ' + [IO.Path]::GetFileName($file)) |
    Set-Content -LiteralPath ($file + '.sha256') -Encoding UTF8
}
Write-Host "ARM64 Release Core + signed Browser ZIP: $artifacts"
Write-Host 'Release artifact identity verified; Android device acceptance NOT RUN.'
