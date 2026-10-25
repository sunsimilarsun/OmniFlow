# OmniFlow Android build environment diagnostic (PowerShell 5.1+).
# Read-only: does not modify PATH, registry, Android SDK, Git or repository data.
$ErrorActionPreference = 'Continue'
Write-Host "=== OmniFlow Android SDK 诊断 ===" -ForegroundColor Cyan
foreach ($name in @('flutter', 'java', 'git', 'python', 'py')) {
    $tool = Get-Command $name -ErrorAction SilentlyContinue
    if ($tool) { Write-Host ($name + ': ' + $tool.Source) }
    else { Write-Warning ($name + ' 未在 PATH 中找到') }
}
Write-Host ("JAVA_HOME = " + $env:JAVA_HOME)
Write-Host ("ANDROID_HOME = " + $env:ANDROID_HOME)
Write-Host ("ANDROID_SDK_ROOT = " + $env:ANDROID_SDK_ROOT)
$paths = @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    (Join-Path $env:LOCALAPPDATA 'Android\Sdk'),
    'C:\Android\Sdk',
    'D:\Android\Sdk'
) | Where-Object { $_ -and $_.Trim() } | Select-Object -Unique
$found = $false
foreach ($path in $paths) {
    if (-not (Test-Path -LiteralPath $path -PathType Container)) { continue }
    $found = $true
    $platform = @(Get-ChildItem -LiteralPath (Join-Path $path 'platforms') -Directory -ErrorAction SilentlyContinue)
    $build = @(Get-ChildItem -LiteralPath (Join-Path $path 'build-tools') -Directory -ErrorAction SilentlyContinue)
    $adb = Test-Path -LiteralPath (Join-Path $path 'platform-tools\adb.exe')
    Write-Host ("SDK：{0} · platforms={1} · build-tools={2} · adb={3}" -f
        $path, $platform.Count, $build.Count, $adb)
}
if (-not $found) {
    Write-Warning "未发现 Android SDK。请在 Android Studio > Settings > Android SDK 查看 SDK Location。"
}
if (Get-Command flutter -ErrorAction SilentlyContinue) {
    Write-Host '=== flutter doctor -v ===' -ForegroundColor Cyan
    & flutter doctor -v
}
Write-Host '诊断结束；未更改系统配置。'
