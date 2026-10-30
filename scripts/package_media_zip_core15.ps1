param(
  [Parameter(Mandatory)][string]$Output,
  [Parameter(Mandatory)][string]$CoreApk,
  [Parameter(Mandatory)][string]$ExpectedCoreApkSha256,
  [Parameter(Mandatory)][string]$CoreAar,
  [Parameter(Mandatory)][string]$MediaAar,
  [Parameter(Mandatory)][string]$RuntimeDirectory,
  [Parameter(Mandatory)][string]$ResourceInputs,
  [Parameter(Mandatory)][string]$D8Jar,
  [Parameter(Mandatory)][string[]]$SharedLibraries,
  [string[]]$AnnotationLibraries = @(),
  [Parameter(Mandatory)][string]$OptionalDependencyProof,
  [Parameter(Mandatory)][ValidateSet('local-test')][string]$SigningPurpose,
  [string]$Python = 'python',
  [string]$AndroidSdk = 'D:\Android\Sdk',
  [string]$BuildToolsVersion = '35.0.0',
  [int]$ModuleVersion = 2
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (Test-Path -LiteralPath $Output) { throw 'Output must be a fresh directory' }
if ($ModuleVersion -lt 2) { throw 'APK-bound Media requires version 2 or newer' }
if ($ExpectedCoreApkSha256 -cnotmatch '^[0-9a-fA-F]{64}$' -or
    (Get-FileHash -LiteralPath $CoreApk -Algorithm SHA256).Hash.ToLowerInvariant() -ne $ExpectedCoreApkSha256.ToLowerInvariant()) {
  throw 'Core APK differs from explicitly pinned bytes'
}
foreach ($name in @('OMNIFLOW_RELEASE_KEYSTORE', 'OMNIFLOW_RELEASE_KEY_ALIAS',
    'OMNIFLOW_RELEASE_STORE_PASSWORD', 'OMNIFLOW_RELEASE_KEY_PASSWORD')) {
  if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
    throw "Missing signing environment variable: $name"
  }
}
$buildTools = Join-Path $AndroidSdk ('build-tools/' + $BuildToolsVersion)
$androidJar = Join-Path $AndroidSdk 'platforms/android-36/android.jar'
$aapt2 = Join-Path $buildTools 'aapt2.exe'
$aapt = Join-Path $buildTools 'aapt.exe'
$apksigner = Join-Path $buildTools 'apksigner.bat'
foreach ($file in (@($CoreAar, $MediaAar, $ResourceInputs, $D8Jar, $androidJar, $aapt2, $aapt, $apksigner, $env:OMNIFLOW_RELEASE_KEYSTORE, $OptionalDependencyProof) + $SharedLibraries + $AnnotationLibraries)) {
  if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Required input missing: $file" }
}
function Invoke-Checked([scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) { throw "Media local-test packaging failed (exit $LASTEXITCODE)" }
}
New-Item -ItemType Directory -Path $Output | Out-Null
$Output = (Resolve-Path -LiteralPath $Output).Path
$binding = Join-Path $Output 'resource-binding'
$zip = Join-Path $Output ('OmniFlow-Media-v' + $ModuleVersion + '-local-test.zip')
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US -Dfile.encoding=UTF-8'
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_media_release_aar.py') --core $CoreAar --media $MediaAar --output (Join-Path $Output 'media-aar-boundary.json')
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/media_resource_bridge.py') bind --inputs $ResourceInputs --apk $CoreApk --expected-core-sha256 $ExpectedCoreApkSha256.ToLowerInvariant() --aapt2 $aapt2 --android-jar $androidJar --output $binding
}
Invoke-Checked {
  $shrinkArgs = @('--optional-proof', $OptionalDependencyProof, '--shrink-evidence', (Join-Path $Output 'reachability'))
  foreach ($library in $SharedLibraries) { $shrinkArgs += @('--shared-library', $library) }
  foreach ($library in $AnnotationLibraries) { $shrinkArgs += @('--annotation-library', $library) }
  & $Python (Join-Path $root 'tools/package_media_zip.py') --feature $MediaAar --core $CoreAar --dependencies $RuntimeDirectory --android-jar $androidJar --d8 $D8Jar --output $zip --version $ModuleVersion --core-apk $CoreApk --resource-jar (Join-Path $binding 'media-resource-r.jar') --resource-contract (Join-Path $binding 'host-resource-contract.json') --report (Join-Path $Output 'media-package-info.json') @shrinkArgs
}
Invoke-Checked {
  & jarsigner -keystore $env:OMNIFLOW_RELEASE_KEYSTORE -storepass:env OMNIFLOW_RELEASE_STORE_PASSWORD -keypass:env OMNIFLOW_RELEASE_KEY_PASSWORD -digestalg SHA-256 $zip $env:OMNIFLOW_RELEASE_KEY_ALIAS
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_media_zip_release_pair.py') --apk $CoreApk --module-zip $zip --aapt $aapt --aapt2 $aapt2 --apksigner $apksigner --signing-purpose $SigningPurpose --output (Join-Path $Output 'media-pair-info.json')
}
Invoke-Checked {
  & $Python (Join-Path $root 'tools/verify_zip_binary_compatibility.py') --core $CoreApk --module $zip --output (Join-Path $Output 'media-binary-info.json')
}
$inputs = foreach ($file in @($CoreApk, $CoreAar, $MediaAar, $ResourceInputs, $D8Jar)) {
  @{ path = [IO.Path]::GetFullPath($file); sha256 = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() }
}
@{ signingPurpose = $SigningPurpose; moduleVersion = $ModuleVersion; inputs = @($inputs);
   androidDeviceTested = $false; githubActionsUsed = $false } |
  ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $Output 'media-build-inputs.json') -Encoding utf8
((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' + [IO.Path]::GetFileName($zip)) |
  Set-Content -LiteralPath ($zip + '.sha256') -Encoding utf8
Write-Host "Signed local-test Media ZIP with verified Core resource IDs: $zip"
Write-Host 'Static acceptance only; Android ART, playback, background services and notifications require device acceptance.'
