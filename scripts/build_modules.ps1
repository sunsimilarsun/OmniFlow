param(
  [ValidateSet('core','browser','media','notes','todo','rss','ai','home','actions')]
  [string[]]$Modules = @('core','browser','media','notes','todo','rss','ai','home','actions'),
  [string]$Output = '',
  [string]$Python = 'python'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Output) { $Output = Join-Path $root 'build/independent-modules' }
$Output = [IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$results = [Collections.Generic.List[object]]::new()
foreach ($module in $Modules) {
  $project = Join-Path $Output $module
  $stageLog = Join-Path $Output ($module + '-stage.log')
  $buildLog = Join-Path $Output ($module + '-build.log')
  $row = [ordered]@{ module=$module; stage=$false; analysis=$false; apk=$false; aar=$false; error=$null }
  try {
    Write-Host "Preparing isolated $module sources"
    & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module $module --output $project *> $stageLog
    if ($LASTEXITCODE -ne 0) { throw "Source staging failed; inspect $stageLog" }
    $row.stage = $true
    Push-Location $project
    try {
      & flutter pub get --offline *> $buildLog
      if ($LASTEXITCODE -ne 0) { throw 'Pinned dependencies unavailable in local cache' }
      & flutter analyze --no-fatal-infos --no-pub lib *>> $buildLog
      if ($LASTEXITCODE -ne 0) { throw 'Isolated Dart analysis failed' }
      $row.analysis = $true
      Write-Host "Compiling Core + $module"
      Push-Location android
      try {
        # The Flutter Gradle plugin compiles the selected Dart entry and creates
        # the APK. Offline mode avoids repository probes for cached artifacts.
        $targets = @(':app:assembleDebug', ':core:assembleDebug')
        if ($module -ne 'core') { $targets += ':feature:assembleDebug' }
        & .\gradlew.bat @targets '-Ptarget=lib/main_module.dart' --offline --console=plain *>> $buildLog
        if ($LASTEXITCODE -ne 0) { throw 'Independent Android/Flutter compilation failed' }
        $row.apk = $true
        $row.aar = $true
      } finally { Pop-Location }
    } finally { Pop-Location }
  } catch {
    $row.error = $_.Exception.Message
    Write-Host "$module failed: $($row.error)"
  }
  $results.Add([pscustomobject]$row)
  ConvertTo-Json -InputObject @($results) -Depth 5 | Set-Content -LiteralPath (Join-Path $Output 'build-results.json') -Encoding utf8
  if ($row.aar) { Write-Host "$module APK and separate Android libraries compiled" }
}
if (@($results | Where-Object { -not $_.aar }).Count) { exit 1 }
Write-Host 'All selected profiles compiled. These are isolated verification hosts, not dynamic splits.'
