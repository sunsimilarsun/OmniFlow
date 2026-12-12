param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$Core13Apk,
  [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedCoreSha256,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [string]$DebugKeystore = $(if ($env:ANDROID_USER_HOME) {
    Join-Path $env:ANDROID_USER_HOME 'debug.keystore'
  } else {
    Join-Path $env:USERPROFILE '.android/debug.keystore'
  }),
  [int]$ModuleVersion = 1,
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (-not (Test-Path -LiteralPath $Core13Apk -PathType Leaf)) { throw 'Core13 APK not found' }
if ((Get-FileHash -LiteralPath $Core13Apk -Algorithm SHA256).Hash -ine $ExpectedCoreSha256) {
  throw 'Core APK does not match the explicitly selected baseline SHA-256'
}
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 compiler not found' }
if (-not (Test-Path -LiteralPath $DebugKeystore -PathType Leaf)) { throw 'Local signing keystore not found' }
if (Test-Path -LiteralPath $Output) { throw 'Output must be a new directory' }
New-Item -ItemType Directory -Path $Output | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path

function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw ('Build step failed with exit code ' + $LASTEXITCODE) }
}
$buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android Build Tools unavailable' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$androidJar = Join-Path $AndroidSdk 'platforms/android-36/android.jar'
if (-not (Test-Path $androidJar)) { throw 'Android 36 platform unavailable' }

# Core 13 release must be the actual APK, not a source manifest or a debug-class stub.
$badging = (& $aapt dump badging $Core13Apk | Select-String "^package:")
if ($LASTEXITCODE -ne 0 -or -not $badging -or
    $badging.Line -notmatch "versionCode='(\d+)'" -or [int]$Matches[1] -lt 13) {
  throw 'Paired APK must satisfy the module minimum Core versionCode 13'
}
$apkCertificate = & $apksigner verify --print-certs $Core13Apk
if ($LASTEXITCODE -ne 0) { throw 'Core13 APK signature is invalid' }
$apkDigest = [regex]::Match(($apkCertificate -join "`n"),
  'certificate SHA-256 digest: ([0-9a-fA-F]{64})').Groups[1].Value.ToLowerInvariant()
if (!$apkDigest) { throw 'Core13 signer digest unavailable' }

$project = Join-Path $Output 'rss-project'
Invoke-Checked { & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module rss --output $project }
if ($RunTests) {
  Invoke-Checked { & $Python -m unittest discover -s (Join-Path $root 'tools') -p test_rss_zip_contract.py -v }
  $gradleFile = Join-Path $project 'android/feature/build.gradle.kts'
  Add-Content -LiteralPath $gradleFile -Value @'
dependencies {
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.robolectric:robolectric:4.14.1")
  testImplementation("androidx.test:core:1.6.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  $tests = Join-Path $project 'android/feature/src/test/kotlin/dev/omniflow/omniflow'
  New-Item -ItemType Directory -Force $tests | Out-Null
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/RssDomainTest.kt') -Destination $tests
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/RssStateStoreTest.kt') -Destination $tests
  Copy-Item -LiteralPath (Join-Path $root 'native/android/test/RssEntrypointTest.kt') -Destination $tests
}
Push-Location $project
try { Invoke-Checked { flutter pub get } }
finally { Pop-Location }
Push-Location (Join-Path $project 'android')
try {
  if ($RunTests) { Invoke-Checked { .\gradlew.bat :feature:testDebugUnitTest --no-daemon } }
  Invoke-Checked { .\gradlew.bat :feature:assembleDebug :core:assembleDebug --no-daemon }
} finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts | Out-Null
$zip = Join-Path $artifacts 'OmniFlow-RSS-v1.zip'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/package_rss_zip.py') `
    --feature (Join-Path $project 'build/feature/outputs/aar/feature-debug.aar') `
    --core (Join-Path $project 'build/core/outputs/aar/core-debug.aar') `
    --android-jar $androidJar --d8 $D8Jar --output $zip --version $ModuleVersion
}
# Only local test certificates. No production signing key is committed or generated.
Invoke-Checked {
  & jarsigner -keystore $DebugKeystore -storepass android -keypass android `
    -sigalg SHA256withRSA -digestalg SHA-256 $zip androiddebugkey
}
Invoke-Checked { & jarsigner -verify $zip }
$zipCert = & keytool '-J-Duser.language=en' -printcert -jarfile $zip
if ($LASTEXITCODE -ne 0) { throw 'RSS ZIP signer unreadable' }
$zipDigest = [regex]::Match(($zipCert -join "`n"),
  'SHA256:\s*([0-9a-fA-F:]{95})').Groups[1].Value.Replace(':', '').ToLowerInvariant()
if (!$zipDigest -or $apkDigest -ne $zipDigest) {
  throw 'RSS ZIP signing certificate does not match installed Core13 APK'
}
$compatibility = Join-Path $Output 'rss-core13-binary-compatibility.json'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') `
    --core $Core13Apk --module $zip --output $compatibility
}
((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant() +
  '  OmniFlow-RSS-v1.zip') | Set-Content -LiteralPath ($zip + '.sha256')
Copy-Item -LiteralPath $Core13Apk -Destination (Join-Path $artifacts 'OmniFlow-Core13-reference.apk')
Write-Host "Local signed RSS ZIP and Core13 reference APK: $artifacts"
Write-Host 'Core13 DEX ABI and certificate checks passed; Android device ART/loading is NOT verified.'
