param(
  [string]$Output = ''
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Output) { $Output = Join-Path $root 'build/core-only' }
if (-not (Get-Command flutter -ErrorAction SilentlyContinue)) {
  throw 'Flutter SDK unavailable; Core-only Android build NOT_RUN'
}
$python = Get-Command python -ErrorAction SilentlyContinue
$pyLauncher = Get-Command py -ErrorAction SilentlyContinue
if (-not $python -and -not $pyLauncher) { throw 'Python 3 is required' }
$checkArgs = @('-m', 'unittest', 'discover', '-s',
                (Join-Path $root 'tools'), '-p', 'test_module_capability_contract.py')
if ($python) { & python @checkArgs }
else { & py -3 @checkArgs }
if ($LASTEXITCODE -ne 0) { throw 'Core capability contract validation failed' }
$profileArgs = @((Join-Path $root 'tools/stage_core_profile.py'),
          '--root', $root, '--output', $Output)
if ($python) { & python @profileArgs }
else { & py -3 @profileArgs }
if ($LASTEXITCODE -ne 0) { throw 'Core-only stage preflight refused' }
Push-Location $Output
try {
  & flutter pub get
  if ($LASTEXITCODE -ne 0) { throw 'Core-only pub get failed' }
  & flutter analyze --no-fatal-infos lib
  if ($LASTEXITCODE -ne 0) { throw 'Core-only Flutter analysis failed' }
  & flutter build apk --debug --target lib/main_core.dart
  if ($LASTEXITCODE -ne 0) { throw 'Core-only APK build failed' }
} finally {
  Pop-Location
}
Write-Host 'Core-only candidate built; Android device acceptance is still required.'
