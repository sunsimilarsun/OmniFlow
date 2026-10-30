param(
  [Parameter(Mandatory)][string]$Output,
  [string]$Python = 'python',
  [string]$FlutterSdk = 'D:\Android\Flutter\flutter-3.35.7',
  [switch]$RunTests
)
$ErrorActionPreference = 'Stop'
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$env:Path = (Join-Path $FlutterSdk 'bin') + ';' + $env:Path
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Media Release build step failed (exit $LASTEXITCODE)" }
}

New-Item -ItemType Directory -Path $Output -Force | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$project = Join-Path $Output 'media-project'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/stage_module_profile.py') --root $root --module media --output $project
}
# Standalone library resource verification needs the unchanged host theme
# referenced by its manifest. This does not provide Media3 runtime resources.
$featureValues = Join-Path $project 'android/feature/src/main/res/values'
New-Item -ItemType Directory -Force -Path $featureValues | Out-Null
[xml]$hostThemes = Get-Content -LiteralPath (Join-Path $project 'android/app/src/main/res/values/omniflow_glass_theme.xml') -Raw
$browserTheme = $hostThemes.resources.style | Where-Object { $_.name -eq 'OmniFlowBrowserTheme' }
if (-not $browserTheme) { throw 'Host Browser theme missing' }
('<resources>' + $browserTheme.OuterXml + '</resources>') | Set-Content -LiteralPath (Join-Path $featureValues 'omniflow_host_theme.xml') -Encoding utf8
if ($RunTests) {
  foreach ($pattern in @('test_media_zip_host_boundary.py', 'test_verify_media_release_aar.py')) {
    Invoke-Checked {
      & $Python -m unittest discover -s (Join-Path $root 'tools') -p $pattern -v
    }
  }
}
Push-Location $project
try {
  Invoke-Checked { & flutter pub get }
  Invoke-Checked { & flutter analyze --no-fatal-infos --no-pub lib }
  Push-Location 'android'
  try {
    Invoke-Checked {
      & .\gradlew.bat ':core:assembleRelease' ':feature:assembleRelease' '--no-daemon'
    }
  }
  finally { Pop-Location }
}
finally { Pop-Location }

$artifacts = Join-Path $Output 'artifacts'
New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
$coreAar = Join-Path $artifacts 'OmniFlow-Core-release.aar'
$mediaAar = Join-Path $artifacts 'OmniFlow-Media-release.aar'
Copy-Item -LiteralPath (Join-Path $project 'build/core/outputs/aar/core-release.aar') -Destination $coreAar
Copy-Item -LiteralPath (Join-Path $project 'build/feature/outputs/aar/feature-release.aar') -Destination $mediaAar
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_media_release_aar.py') --core $coreAar --media $mediaAar --output (Join-Path $Output 'media-aar-boundary.json')
}
foreach ($file in @($coreAar, $mediaAar)) {
  ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLower() + '  ' + [IO.Path]::GetFileName($file)) |
    Set-Content -LiteralPath ($file + '.sha256') -Encoding UTF8
}
Write-Host "Core + Media isolated Release AAR compiled: $artifacts"
Write-Host 'These AARs are NOT installable ZIPs. Media3 host/resource/device work remains.'
