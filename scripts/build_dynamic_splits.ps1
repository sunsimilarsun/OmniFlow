param(
  [Parameter(Mandatory=$true)][string]$Output,
  [Parameter(Mandatory=$true)][string]$Bundletool,
  [string]$AndroidSdk = $env:ANDROID_SDK_ROOT,
  [string]$DebugKeystore = '',
  [string]$FlutterSdk = '',
  [string]$Python = ''
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if ($FlutterSdk) {
  $flutterBin = Join-Path ([IO.Path]::GetFullPath($FlutterSdk)) 'bin'
  if (-not (Test-Path -LiteralPath (Join-Path $flutterBin 'flutter.bat') -PathType Leaf)) { throw 'FlutterSdk must contain bin/flutter.bat.' }
  $env:PATH = $flutterBin + ';' + $env:PATH
}
$Output = [IO.Path]::GetFullPath($Output)
if (Test-Path -LiteralPath $Output) { throw 'Choose a new output directory; existing evidence is never overwritten.' }
if (-not (Test-Path -LiteralPath $Bundletool -PathType Leaf)) { throw 'A local bundletool-all JAR is required.' }
if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_HOME }
if (-not $DebugKeystore) {
  $androidUser = if ($env:ANDROID_USER_HOME) { $env:ANDROID_USER_HOME } else { Join-Path $env:USERPROFILE '.android' }
  $DebugKeystore = Join-Path $androidUser 'debug.keystore'
}
if (-not (Test-Path -LiteralPath $DebugKeystore -PathType Leaf)) { throw 'Existing Android debug signing key is required.' }
$pythonPrefix = @()
if (-not $Python) {
  if (Get-Command py -ErrorAction SilentlyContinue) { $Python = 'py'; $pythonPrefix = @('-3') }
  else { $Python = 'python' }
}
$buildTools = Get-ChildItem -LiteralPath (Join-Path $AndroidSdk 'build-tools') -Directory |
  Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
  Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $buildTools) { throw 'Android SDK build-tools are required.' }
New-Item -ItemType Directory -Path $Output | Out-Null
$logs = Join-Path $Output 'validation'
$project = Join-Path $Output 'project'
$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $logs,$artifacts | Out-Null
& $Python @pythonPrefix (Join-Path $root 'tools/stage_dynamic_splits.py') --root $root --output $project *> (Join-Path $logs 'stage.log')
if ($LASTEXITCODE -ne 0) { throw 'Native split staging failed; see validation/stage.log.' }
Push-Location $project
try {
  & flutter pub get --offline *> (Join-Path $logs 'pub.log')
  if ($LASTEXITCODE -ne 0) { throw 'Pinned Flutter dependencies unavailable.' }
  & flutter analyze --no-pub --no-fatal-infos lib *> (Join-Path $logs 'analyze.log')
  if ($LASTEXITCODE -ne 0) { throw 'Core Dart analysis failed.' }
  # First compile a Core-only APK; then compile and bundle native feature code.
  & .\android\gradlew.bat -p android :app:assembleDebug '-Ptarget=lib/main_core.dart' --offline --console=plain *> (Join-Path $logs 'core-build.log')
  if ($LASTEXITCODE -ne 0) { throw 'Core-only Android compilation failed.' }
  & .\android\gradlew.bat -p android :app:bundleDebug '-Ptarget=lib/main_core.dart' --offline --console=plain *> (Join-Path $logs 'split-build.log')
  if ($LASTEXITCODE -ne 0) { throw 'Native feature bundle compilation failed.' }
} finally { Pop-Location }
$aab = Join-Path $project 'build/app/outputs/bundle/debug/app-debug.aab'
$apks = Join-Path $Output 'OmniFlow-native.apks'
& java -jar $Bundletool build-apks "--bundle=$aab" "--output=$apks" "--ks=$DebugKeystore" '--ks-key-alias=androiddebugkey' '--ks-pass=pass:android' '--key-pass=pass:android' *> (Join-Path $logs 'bundletool.log')
if ($LASTEXITCODE -ne 0) { throw 'Signed APK set generation failed.' }
# Select one SDK variant through bundletool's targeting metadata. The archive
# may contain other SDK variants; mixing their APKs would create duplicate IDs.
# ABI/density/language splits are disabled in the staged project, so this
# conservative minimum-SDK spec retains all supported configurations in Core.
$deviceSpec = Join-Path $Output 'portable-device-spec.json'
$spec = [ordered]@{
  supportedAbis = @('arm64-v8a', 'armeabi-v7a', 'x86_64')
  supportedLocales = @('zh', 'en')
  screenDensity = 420
  sdkVersion = 24
}
[IO.File]::WriteAllText($deviceSpec, ($spec | ConvertTo-Json -Depth 3), [Text.UTF8Encoding]::new($false))
$selectedApks = Join-Path $Output 'selected-apks'
& java -jar $Bundletool extract-apks "--apks=$apks" "--device-spec=$deviceSpec" '--modules=_ALL_' '--include-metadata' "--output-dir=$selectedApks" *> (Join-Path $logs 'bundletool-extract.log')
if ($LASTEXITCODE -ne 0) { throw 'SDK-targeted APK extraction failed.' }
$names = @{ 'base'='Core'; 'media'='Media'; 'browser'='Browser'; 'home'='Home' }
$expected = @($names.Keys | ForEach-Object { $_+'-master.apk' })
$actual = @(Get-ChildItem -LiteralPath $selectedApks -Recurse -File -Filter '*.apk')
if ($actual.Count -ne $expected.Count -or
    @(Compare-Object $expected @($actual.Name)).Count -or
    @($actual | Where-Object { $_.DirectoryName -ne $selectedApks }).Count) {
  throw 'Unexpected/configuration APKs selected; do not distribute an incomplete or mixed-variant set.'
}
foreach ($id in $names.Keys) {
  Copy-Item -LiteralPath (Join-Path $selectedApks ($id+'-master.apk')) -Destination (Join-Path $artifacts ('OmniFlow-'+$names[$id]+'.apk'))
}
& $Python @pythonPrefix (Join-Path $root 'tools/verify_dynamic_splits.py') --root $root --project $project --artifacts $artifacts --aapt (Join-Path $buildTools.FullName 'aapt.exe') --apksigner (Join-Path $buildTools.FullName 'apksigner.bat') --output (Join-Path $Output 'verification.json')
if ($LASTEXITCODE -ne 0) { throw 'APK identity, signature or source isolation verification failed.' }
Get-ChildItem -LiteralPath $artifacts -Filter '*.apk' | ForEach-Object {
  $hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
  ($hash+'  '+$_.Name) | Set-Content -LiteralPath ($_.FullName+'.sha256') -Encoding ascii
}
Write-Host "Core + Media/Browser/Home Split APKs verified: $artifacts"
Write-Host 'Notes/Todo/RSS/AI/Actions require a deferred Dart payload and are not emitted. Device installation is a separate acceptance check.'
