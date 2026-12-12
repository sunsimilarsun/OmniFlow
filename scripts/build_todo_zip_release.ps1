param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$D8Jar,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [int]$ModuleVersion = 1,
  [string]$CoreApk = '',
  [string]$ExpectedCoreSha256 = '',
  [ValidateSet('production', 'local-test')][string]$SigningPurpose = 'production',
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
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
if ($ModuleVersion -lt 1) { throw 'ModuleVersion must be positive' }
if (-not (Test-Path -LiteralPath $env:OMNIFLOW_RELEASE_KEYSTORE -PathType Leaf)) {
  throw 'Release keystore file is missing'
}
if ($SigningPurpose -eq 'production' -and [IO.Path]::GetFileName($env:OMNIFLOW_RELEASE_KEYSTORE) -eq 'debug.keystore') {
  throw 'Debug keystore is not a production identity'
}
if (-not (Test-Path -LiteralPath $D8Jar -PathType Leaf)) { throw 'D8 compiler is missing' }
if (-not (Test-Path -LiteralPath (Join-Path $AndroidSdk 'platforms/android-36/android.jar') -PathType Leaf)) {
  throw 'Android SDK platform 36 is unavailable'
}
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if ($CoreApk) {
  if (-not (Test-Path -LiteralPath $CoreApk -PathType Leaf)) { throw 'Existing Core APK missing' }
  $CoreApk = [IO.Path]::GetFullPath($CoreApk)
  if ($ExpectedCoreSha256 -and (Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash -ne $ExpectedCoreSha256) {
    throw 'Existing Core APK does not match ExpectedCoreSha256'
  }
}
if (-not $CoreApk -and $SigningPurpose -eq 'local-test') { throw 'Local-test ZIP build requires an existing Core APK' }
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Todo release build step failed (exit $LASTEXITCODE)" }
}
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$core = Join-Path $Output 'core-project'
$todo = Join-Path $Output 'todo-project'
$logFile = Join-Path $Output 'todo-release-build.log'
Start-Transcript -LiteralPath $logFile | Out-Null
try {
  if (-not $CoreApk) { Invoke-Checked {
    & $Python (Join-Path $root 'tools/stage_core_profile.py') --root $root --output $core --release-signing production
  } }
  Invoke-Checked {
    & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module todo --output $todo
  }
  if ($RunTests) {
    Invoke-Checked {
      & $Python -m unittest discover -s (Join-Path $root 'tools') -p 'test_todo_zip_delivery.py' -v
    }
    $testSources = Join-Path $todo 'android/feature/src/test/kotlin/dev/omniflow/omniflow'
    New-Item -ItemType Directory -Force $testSources | Out-Null
    foreach ($name in @('TodoFileStoreTest.kt', 'NativeTodoSearchTest.kt')) {
      Copy-Item -LiteralPath (Join-Path $root "native/android/test/$name") -Destination $testSources
    }
    Add-Content -LiteralPath (Join-Path $todo 'android/feature/build.gradle.kts') -Value @'
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
android { testOptions { unitTests.isIncludeAndroidResources = true } }
'@
  }
  $projects = if ($CoreApk) { @($todo) } else { @($core, $todo) }
  foreach ($project in $projects) {
    Push-Location $project
    try { Invoke-Checked { & flutter pub get } } finally { Pop-Location }
  }
  Push-Location (Join-Path $todo 'android')
  try {
    if ($RunTests) {
      Invoke-Checked { & .\gradlew.bat ':feature:testDebugUnitTest' '--no-daemon' '--console=plain' }
    }
    Invoke-Checked {
      & .\gradlew.bat ':feature:assembleRelease' ':core:assembleRelease' '--no-daemon' '--console=plain'
    }
  } finally { Pop-Location }
  if (-not $CoreApk) { Push-Location $core
  try {
    Invoke-Checked {
      & flutter build apk --release --target lib/main_core.dart --target-platform android-arm64 --split-debug-info (Join-Path $Output 'symbols')
    }
  } finally { Pop-Location } }
  $artifacts = Join-Path $Output 'artifacts'
  New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
  $apk = Join-Path $artifacts 'OmniFlow-Core-arm64-release.apk'
  $zip = Join-Path $artifacts 'OmniFlow-Todo.zip'
  $originalApk = if ($CoreApk) { $CoreApk } else { Join-Path $core 'build/app/outputs/flutter-apk/app-release.apk' }
  if (-not (Test-Path -LiteralPath $originalApk -PathType Leaf)) {
    throw 'Built Core APK is unavailable'
  }
  Copy-Item -LiteralPath $originalApk -Destination $apk
  Invoke-Checked {
    & $Python (Join-Path $root 'tools/package_todo_zip.py') --feature (Join-Path $todo 'build/feature/outputs/aar/feature-release.aar') --core (Join-Path $todo 'build/core/outputs/aar/core-release.aar') --android-jar (Join-Path $AndroidSdk 'platforms/android-36/android.jar') --d8 $D8Jar --output $zip --version $ModuleVersion
  }
  # Pass passwords via JDK's environment-variable options; never expose them in the command line.
  Invoke-Checked {
    & jarsigner -keystore $env:OMNIFLOW_RELEASE_KEYSTORE -storepass:env OMNIFLOW_RELEASE_STORE_PASSWORD -keypass:env OMNIFLOW_RELEASE_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_RELEASE_KEY_ALIAS
  }
  $buildTools = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
    Sort-Object Name -Descending | Select-Object -First 1
  if (-not $buildTools) { throw 'Android Build Tools unavailable' }
  $aapt = Join-Path $buildTools.FullName 'aapt.exe'
  $apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
  if (-not $CoreApk) { Invoke-Checked {
    & $Python (Join-Path $root 'tools/verify_core_release.py') --root $root --project $core --apk $apk --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'core-release-info.json')
  } }
  Invoke-Checked {
    & $Python (Join-Path $root 'tools/verify_todo_release_pair.py') --apk $apk --module-zip $zip --aapt $aapt --apksigner $apksigner --output (Join-Path $Output 'todo-release-info.json') --signing-purpose $SigningPurpose
  }
  Invoke-Checked {
    & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $apk --module $zip --output (Join-Path $Output 'todo-binary-info.json')
  }
  foreach ($artifact in @($apk, $zip)) {
    $digest = (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
    ($digest + '  ' + [IO.Path]::GetFileName($artifact)) |
      Set-Content -LiteralPath ($artifact + '.sha256') -Encoding UTF8
  }
  Write-Host "Core 13 + Todo signed ZIP artifacts are in $artifacts"
  Write-Host 'Signature verification is not a device/alarm acceptance test.'
} finally {
  Stop-Transcript | Out-Null
}
