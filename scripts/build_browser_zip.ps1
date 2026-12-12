param(
  [Parameter(Mandatory)][string]$Output,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$DebugKeystore = $(if ($env:ANDROID_USER_HOME) { Join-Path $env:ANDROID_USER_HOME 'debug.keystore' } else { Join-Path $env:USERPROFILE '.android/debug.keystore' }),
  [int]$ModuleVersion = 2,
  [Alias('CoreApk')][string]$Core13Apk = '',
  [string]$ExpectedCoreSha256 = '',
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if ($Core13Apk) {
  if (-not (Test-Path -LiteralPath $Core13Apk -PathType Leaf)) { throw 'Core13 APK file not found' }
  $Core13Apk = [IO.Path]::GetFullPath($Core13Apk)
  if ($ExpectedCoreSha256 -notmatch '^[0-9a-fA-F]{64}$' -or
      (Get-FileHash -LiteralPath $Core13Apk -Algorithm SHA256).Hash -ne $ExpectedCoreSha256) {
    throw 'Existing Core APK must match the explicitly pinned SHA256'
  }
}
if (Test-Path -LiteralPath $Output) { throw 'Output must be a new directory' }
New-Item -ItemType Directory -Path $Output | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Action) { & $Action; if ($LASTEXITCODE -ne 0) { throw 'Build step failed' } }
$core = Join-Path $Output 'core-project'
$browser = Join-Path $Output 'browser-project'
if (-not $Core13Apk) {
  Invoke-Checked { & $Python (Join-Path $root 'tools/stage_core_profile.py') --root $root --output $core }
}
Invoke-Checked { & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module browser --output $browser }
$export = @'
tasks.register<Copy>("exportZipRuntime") {
    from(configurations.getByName("debugRuntimeClasspath").incoming.artifactView {
        componentFilter { id -> id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
            id.group in listOf("com.squareup.okhttp3", "com.squareup.okio") }
        attributes { attribute(org.gradle.api.attributes.Attribute.of("artifactType", String::class.java), "jar") }
    }.files)
    into(layout.buildDirectory.dir("zip-runtime"))
}
'@
Add-Content -LiteralPath (Join-Path $browser 'android/feature/build.gradle.kts') -Value $export
if ($RunTests) {
  Invoke-Checked { & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_package_browser_core13.py' -v }
  Add-Content -LiteralPath (Join-Path $browser 'android/feature/build.gradle.kts') -Value @'
dependencies {
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.robolectric:robolectric:4.14.1")
 testImplementation("androidx.test:core:1.6.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  $tests = Join-Path $browser 'android/feature/src/test'
  $kotlin = Join-Path $tests 'kotlin/dev/omniflow/omniflow'
  $assets = Join-Path $tests 'assets/omniflow'
  $resources = Join-Path $tests 'res'
  New-Item -ItemType Directory -Force $kotlin,$assets,$resources | Out-Null
  Copy-Item (Join-Path $root 'native/android/test/ZipProbe*Test.kt') $kotlin
  Copy-Item (Join-Path $root 'native/android/test/BrowserZipIntegrationTest.kt') $kotlin
  Copy-Item (Join-Path $browser 'android/app/src/main/assets/omniflow/module_profile.json') $assets
  Copy-Item (Join-Path $browser 'android/app/src/main/res/*') $resources -Recurse -Force
}
$stagedProjects = if ($Core13Apk) { @($browser) } else { @($core,$browser) }
foreach ($project in $stagedProjects) {
  Push-Location $project
  try { Invoke-Checked { flutter pub get } } finally { Pop-Location }
}
Push-Location (Join-Path $browser 'android')
try {
  if ($RunTests) { Invoke-Checked { .\gradlew.bat :feature:testDebugUnitTest --no-daemon } }
  Invoke-Checked { .\gradlew.bat :feature:assembleDebug :core:assembleDebug :feature:exportZipRuntime --no-daemon }
}
finally { Pop-Location }
if (-not $Core13Apk) {
  Push-Location (Join-Path $core 'android')
  try { Invoke-Checked { .\gradlew.bat :app:assembleDebug '-Ptarget=lib/main_core.dart' --no-daemon } }
  finally { Pop-Location }
}
$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts | Out-Null
$zip = Join-Path $artifacts 'OmniFlow-Browser.zip'
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory | Sort-Object Name -Descending | Select-Object -First 1
Invoke-Checked { & $Python (Join-Path $root 'tools/package_browser_zip.py') --feature (Join-Path $browser 'build/feature/outputs/aar/feature-debug.aar') --core (Join-Path $browser 'build/core/outputs/aar/core-debug.aar') --dependencies (Join-Path $browser 'build/feature/zip-runtime') --android-jar (Join-Path $AndroidSdk 'platforms/android-36/android.jar') --d8 $D8Jar --output $zip --version $ModuleVersion }
# Debug build only: the Android debug key password is public, not a release credential.
Invoke-Checked { jarsigner -keystore $DebugKeystore -storepass android -keypass android -sigalg SHA256withRSA -digestalg SHA-256 $zip androiddebugkey }
Invoke-Checked { jarsigner -verify $zip }
$apk = Join-Path $artifacts 'OmniFlow-Core.apk'
if ($Core13Apk) {
  Copy-Item -LiteralPath $Core13Apk -Destination $apk
  $aapt = Join-Path $buildTools.FullName 'aapt.exe'
  if (-not (Test-Path -LiteralPath $aapt -PathType Leaf)) { throw 'Android aapt unavailable' }
  $badging = & $aapt dump badging $apk
  if ($LASTEXITCODE -ne 0 -or
      -not ([regex]::IsMatch(($badging -join "`n"), "(?m)^package: name='dev\.omniflow\.omniflow' versionCode='(1[3-9]|[2-9][0-9]|[1-9][0-9]{2,})'"))) {
    throw 'Supplied Core APK must be OmniFlow Core 13 or newer; ABI checks are mandatory'
  }
} else {
  Copy-Item -LiteralPath (Join-Path $core 'build/app/outputs/apk/debug/app-debug.apk') -Destination $apk
}
$apkCertificate = & (Join-Path $buildTools.FullName 'apksigner.bat') verify --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
$zipCertificate = & keytool -printcert -jarfile $zip
if ($LASTEXITCODE -ne 0) { throw 'ZIP certificate could not be read' }
$apkDigest = [regex]::Match(($apkCertificate -join "`n"), 'certificate SHA-256 digest: ([0-9a-fA-F]{64})').Groups[1].Value.ToLower()
$zipDigest = [regex]::Match(($zipCertificate -join "`n"), 'SHA256:\s*([0-9A-Fa-f:]{95})').Groups[1].Value.Replace(':','').ToLower()
if (!$apkDigest -or $apkDigest -ne $zipDigest) { throw 'Core APK and Browser ZIP signing certificates differ' }
if ($Core13Apk) {
  Invoke-Checked { & $Python (Join-Path $root 'tools/verify_zip_release_pair.py') --apk $apk --module-zip $zip --aapt (Join-Path $buildTools.FullName 'aapt.exe') --apksigner (Join-Path $buildTools.FullName 'apksigner.bat') --output (Join-Path $Output 'core13-browser-pair.json') --signing-purpose local-test }
  Invoke-Checked { & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $apk --module $zip --output (Join-Path $Output 'core13-browser-binary-info.json') }
}
foreach ($file in @($apk,$zip)) { ((Get-FileHash -LiteralPath $file).Hash.ToLower() + '  ' + [IO.Path]::GetFileName($file)) | Set-Content -LiteralPath ($file+'.sha256') }
Write-Host "Core APK and signed Browser ZIP: $artifacts (device acceptance still required)"
