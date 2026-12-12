param(
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedCoreSha256,
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [ValidateSet('local-test','production')][string]$SigningPurpose = 'local-test',
  [int]$ModuleVersion = 1,
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$CoreApk = [IO.Path]::GetFullPath($CoreApk)
if (-not (Test-Path -LiteralPath $CoreApk -PathType Leaf)) { throw 'Core13 APK is missing' }
if ((Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash -ine $ExpectedCoreSha256) {
  throw 'Core APK does not match the explicitly selected baseline SHA-256'
}
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 jar/executable is missing' }
$androidJar = Join-Path $AndroidSdk 'platforms/android-36/android.jar'
if (-not (Test-Path -LiteralPath $androidJar -PathType Leaf)) { throw 'Android SDK API36 is required' }
if ($ModuleVersion -lt 1) { throw 'ModuleVersion must be positive' }
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }

# The APK is supplied, never silently rebuilt or re-signed by this script.
# Each secret remains in process environment and is not written to Git.
$prefix = if ($SigningPurpose -eq 'production') { 'OMNIFLOW_RELEASE_' } else { 'OMNIFLOW_TEST_' }
$names = @('KEYSTORE','KEY_ALIAS','STORE_PASSWORD','KEY_PASSWORD')
foreach ($suffix in $names) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($prefix + $suffix))) {
    throw ('Missing signing environment variable: ' + $prefix + $suffix)
  }
}
$keystore = [Environment]::GetEnvironmentVariable($prefix + 'KEYSTORE')
$alias = [Environment]::GetEnvironmentVariable($prefix + 'KEY_ALIAS')
if (-not (Test-Path -LiteralPath $keystore -PathType Leaf)) { throw 'Signing keystore not found' }
if ($SigningPurpose -eq 'production' -and [IO.Path]::GetFileName($keystore) -eq 'debug.keystore') {
  throw 'Cannot release a production ZIP with the debug keystore'
}
# jarsigner -storepass:env and -keypass:env consume the *exact* names above.
$storeVar = $prefix + 'STORE_PASSWORD'
$keyVar = $prefix + 'KEY_PASSWORD'
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Block) {
  & $Block
  if ($LASTEXITCODE -ne 0) { throw ('AI ZIP build step failed with exit code ' + $LASTEXITCODE) }
}
if ($RunTests) {
  Invoke-Checked {
    & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_ai_zip_delivery.py' -v
  }
}
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$stage = Join-Path $Output 'ai-project'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module ai --output $stage
}
if ($RunTests) {
  $featureGradle = Join-Path $stage 'android/feature/build.gradle.kts'
  Add-Content -LiteralPath $featureGradle -Value @'
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  $testDest = Join-Path $stage 'android/feature/src/test/kotlin/dev/omniflow/omniflow'
  New-Item -ItemType Directory -Path $testDest -Force | Out-Null
  foreach ($testFile in @('AiZipHistoryTest.kt', 'AiZipEndpointTest.kt', 'AiZipTransportTest.kt')) {
    Copy-Item -LiteralPath (Join-Path $root ('native/android/test/' + $testFile)) -Destination $testDest
  }
}
Push-Location $stage
try { Invoke-Checked { & flutter pub get } }
finally { Pop-Location }

Push-Location (Join-Path $stage 'android')
try {
  if ($RunTests) {
    Invoke-Checked { & .\gradlew.bat ':feature:testDebugUnitTest' '--no-daemon' }
  }
  Invoke-Checked { & .\gradlew.bat ':feature:assembleRelease' ':core:assembleRelease' '--no-daemon' }
}
finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
$zip = Join-Path $artifacts ('OmniFlow-AI-v' + $ModuleVersion + '-Core13.zip')
Invoke-Checked {
  & $Python (Join-Path $root 'tools/package_ai_zip.py') --feature (Join-Path $stage 'build/feature/outputs/aar/feature-release.aar') --core (Join-Path $stage 'build/core/outputs/aar/core-release.aar') --android-jar $androidJar --d8 $D8Jar --output $zip --version $ModuleVersion
}
Invoke-Checked {
  & jarsigner -keystore $keystore -storepass:env $storeVar -keypass:env $keyVar -digestalg SHA-256 $zip $alias
}

$buildTools = Get-ChildItem -LiteralPath (Join-Path $AndroidSdk 'build-tools') -Directory |
  Sort-Object Name -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android build-tools missing' }
$aapt = Join-Path $buildTools.FullName 'aapt.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_ai_zip_pair.py') --apk $CoreApk --module-zip $zip --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'ai-core13-signature.json') --signing-purpose $SigningPurpose
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $CoreApk --module $zip --output (Join-Path $Output 'ai-core13-abi.json')
}
((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLower() + '  ' +
    [IO.Path]::GetFileName($zip)) |
  Set-Content -LiteralPath ($zip + '.sha256') -Encoding UTF8
Write-Host ('Verified AI signed ZIP and source Core13 APK: ' + $artifacts)
Write-Host 'This does not establish actual Android device/runtime/API acceptance.'
