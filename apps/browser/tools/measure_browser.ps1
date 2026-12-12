[CmdletBinding()]
param(
    [string]$Adb = 'adb.exe',
    [string]$Serial = '',
    [ValidateSet('ManualBenchmark','DebugExtra')][string]$Mode = 'ManualBenchmark',
    [ValidateSet('on','off')][string]$Sniffing = 'on',
    [ValidateRange(3,20)][int]$Repeats = 5,
    [string]$Url = 'http://127.0.0.1:8765/mp4.html',
    [string]$Output = ''
)

# Measures only Browser. Does not install, clear app data, change Search, or invoke CI.
# am force-stop is deliberate for cold starts, and is scoped to dev.omniflow.browser.
$ErrorActionPreference = 'Stop'
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) { throw 'Run device measurement from Windows.' }
$FixtureUri = [Uri]$Url
if ($FixtureUri.Scheme -ne 'http' -or $FixtureUri.Host -notin @('127.0.0.1','localhost') -or
    $FixtureUri.UserInfo -or $FixtureUri.Query -or $FixtureUri.Fragment) {
    throw 'Use an HTTP localhost fixture URL without credentials, query, or fragment. This script records launch output.'
}
$Package = 'dev.omniflow.browser'
$Component = 'dev.omniflow.browser/dev.omniflow.omniflow.BrowserActivity'
$AppRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if (-not $Output) { $Output = Join-Path $AppRoot ('build/performance/' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + $Sniffing) }
$Output = [IO.Path]::GetFullPath($Output)
if (Test-Path $Output) { throw 'Use a new output directory to preserve earlier measurements.' }
New-Item -ItemType Directory -Path $Output -Force | Out-Null
$AdbCommand = Get-Command $Adb -ErrorAction Stop
$Prefix = @(); if ($Serial) { $Prefix = @('-s',$Serial) }
function Invoke-Adb([string[]]$Arguments) {
    $Text = (& $AdbCommand.Source @Prefix @Arguments 2>&1 | Out-String)
    if ($LASTEXITCODE -ne 0) { throw 'ADB command failed; check the selected authorized device.' }
    return $Text
}
$Report = [ordered]@{
    status='NOT_RUN'; package=$Package; mode=$Mode; sniffing=$Sniffing; samples=@()
    startedUtc=[DateTime]::UtcNow.ToString('o'); acceptance='Performance observation only; no media handoff acceptance'
    stateEvidence=$(if ($Mode -eq 'DebugExtra') { 'Requested via debug-only intent; inspect recorded UI to confirm actual state' }
                    else { 'User manually sets persistent sniffing switch; UI hierarchy recorded for confirmation' })
}
try {
    if ((Invoke-Adb @('get-state')).Trim() -ne 'device') { throw 'An authorized Android device is required.' }
    $Info = Invoke-Adb @('shell','dumpsys','package',$Package)
    $Info | Set-Content -Encoding UTF8 (Join-Path $Output 'package.txt')
    if ($Info -notmatch 'versionName=') { throw 'OmniFlow Browser is not installed.' }
    if ($Mode -eq 'DebugExtra' -and $Info -notmatch '\bDEBUGGABLE\b') {
        throw 'DebugExtra is only valid for a debuggable APK; benchmark must use the actual UI switch.'
    }
    $Report.androidVersion = (Invoke-Adb @('shell','getprop','ro.build.version.release')).Trim()
    $Report.model = (Invoke-Adb @('shell','getprop','ro.product.model')).Trim()
    $Report.webView = (Invoke-Adb @('shell','dumpsys','webviewupdate')).Trim()
    if ($Mode -eq 'ManualBenchmark') {
        Write-Host "In Browser, set media discovery to $Sniffing, open the media panel, and verify the visible setting."
        $Answer = Read-Host 'Type READY when the requested switch is actually set'
        if ($Answer -ne 'READY') { throw 'Requested sniffing state was not confirmed; no performance result is accepted.' }
    }
    $Report.status = 'RUNNING'
    for ($Index=1; $Index -le $Repeats; $Index++) {
        Invoke-Adb @('shell','am','force-stop',$Package) | Out-Null
        $LaunchArgs = @('shell','am','start','-W','-n',$Component,'-a','android.intent.action.VIEW','-d',$Url)
        if ($Mode -eq 'DebugExtra') { $LaunchArgs += @('--ez','omniflow.browser.test.sniffing', $(if ($Sniffing -eq 'on') { 'true' } else { 'false' })) }
        $Launch = Invoke-Adb $LaunchArgs
        $Launch | Set-Content -Encoding UTF8 (Join-Path $Output "launch-$Index.txt")
        if ($Launch -notmatch '(?m)^Status:\s*ok\s*$') { throw 'Activity launch did not report Status: ok.' }
        Start-Sleep -Seconds 3
        $Memory = Invoke-Adb @('shell','dumpsys','meminfo',$Package)
        $Memory | Set-Content -Encoding UTF8 (Join-Path $Output "memory-$Index.txt")
        $Graphics = Invoke-Adb @('shell','dumpsys','gfxinfo',$Package)
        $Graphics | Set-Content -Encoding UTF8 (Join-Path $Output "gfx-$Index.txt")
        $Total = [regex]::Match($Launch, '(?m)^TotalTime:\s*(\d+)').Groups[1].Value
        $Wait = [regex]::Match($Launch, '(?m)^WaitTime:\s*(\d+)').Groups[1].Value
        $Pss = [regex]::Match($Memory, '(?m)^\s*TOTAL PSS:\s*(\d+)').Groups[1].Value
        if (-not $Pss) { $Pss = [regex]::Match($Memory, '(?m)^\s*TOTAL\s+(\d+)').Groups[1].Value }
        $Report.samples += @{ run=$Index; totalTimeMs=$(if ($Total) { [int]$Total } else { $null });
            waitTimeMs=$(if ($Wait) { [int]$Wait } else { $null }); totalPssKiB=$(if ($Pss) { [int]$Pss } else { $null }) }
    }
    # Hierarchy is limited to a controlled fixture URL; do not run on a personal page.
    Invoke-Adb @('shell','uiautomator','dump','/sdcard/omniflow-browser-fixture-ui.xml') | Out-Null
    Invoke-Adb @('pull','/sdcard/omniflow-browser-fixture-ui.xml',(Join-Path $Output 'fixture-ui.xml')) | Out-Null
    Invoke-Adb @('shell','rm','/sdcard/omniflow-browser-fixture-ui.xml') | Out-Null
    $Report.status = 'DEVICE_MEASURED'
    $Report.completedUtc = [DateTime]::UtcNow.ToString('o')
    $Report.caveats = @('am TotalTime is activity launch timing, not first-contentful-paint.',
        'PSS is a snapshot three seconds after launch; WebView renderer process memory may be separate.',
        'Compare on/off runs on the same APK, device, fixture, and thermal state; inspect UI evidence.',
        'gfxinfo snapshots alone do not establish smooth scrolling or meaningful frame-rate comparisons.')
} catch {
    $Report.status='BLOCKED_OR_FAILED'; $Report.reason=$_.Exception.Message
    throw
} finally {
    $Json = $Report | ConvertTo-Json -Depth 8
    [IO.File]::WriteAllText((Join-Path $Output 'performance-result.json'), $Json, (New-Object Text.UTF8Encoding $false))
}
