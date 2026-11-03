# Search U3 non-destructive device acceptance evidence collector.
# Does NOT install/uninstall apps, clear data/logs, change permissions or run Actions.
# Requires adb with exactly one authorized Android device (or pass -Serial).
param(
    [string]$Serial = "",
    [string]$OutputDirectory = "build/search-u3-evidence"
)

$ErrorActionPreference = "Stop"
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
    throw "adb is not available; install Android platform-tools on Windows."
}

$devicesOutput = @(& adb devices -l)
if ($LASTEXITCODE -ne 0) { throw "adb devices failed." }
$devices = @($devicesOutput | ForEach-Object {
    if ($_ -match '^(\S+)\s+device(?:\s|$)') { $Matches[1] }
})
if ([string]::IsNullOrWhiteSpace($Serial)) {
    if ($devices.Count -ne 1) {
        throw "Expected exactly one authorized device; specify -Serial explicitly."
    }
    $Serial = $devices[0]
} elseif ($devices -notcontains $Serial) {
    throw "Requested device is not authorized: $Serial"
}

$package = "dev.omniflow.search"
$component = "$package/dev.omniflow.omniflow.SearchMainActivity"
$path = (& adb -s $Serial shell pm path $package | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or -not $path.StartsWith("package:")) {
    throw "OmniFlow Search is not installed. Install a signed build explicitly first."
}

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$prefix = Join-Path $OutputDirectory "search-u3-$stamp"
$before = @(& adb -s $Serial shell dumpsys package $package)
if ($LASTEXITCODE -ne 0) { throw "Package inspection failed." }
$before | Set-Content -Path "$prefix-package-before.txt" -Encoding UTF8

Write-Host "Device: $Serial"
Write-Host "Package: $package"
Write-Host "Start Search; no app data or permissions will be modified."
$start = @(& adb -s $Serial shell am start -W -n $component)
if ($LASTEXITCODE -ne 0 -or $start -match 'Error:|Exception:') {
    throw "Search launcher failed to start. Inspect adb output: $($start -join ' ')"
}
$start | Set-Content -Path "$prefix-launch.txt" -Encoding UTF8

Write-Host "Manually verify the following on the device:"
Write-Host "  (1) Open and close Sources/Shortcuts manager 20 times, no crash."
Write-Host "  (2) Edit/cancel a rule; toggle one; set default; return and re-open."
Write-Host "  (3) Filter, expand paged lists, rotate, and verify saved shortcut identity."
Write-Host "  (4) Revoke Contacts/Calendar permission only if you intend to test it."
Write-Host "  (5) Test valid and invalid import ONLY with a backup of your own rules."
Read-Host "Press Enter when manual checks are finished"

$after = @(& adb -s $Serial shell dumpsys package $package)
$after | Set-Content -Path "$prefix-package-after.txt" -Encoding UTF8
$crash = @(& adb -s $Serial logcat -b crash -d -v time)
$crash | Set-Content -Path "$prefix-crash-log.txt" -Encoding UTF8

$notes = @(
    "OmniFlow Search U3 evidence; UTC: $((Get-Date).ToUniversalTime().ToString('o'))"
    "Device serial: $Serial"
    "Package: $package"
    "IMPORTANT: No automated test can open the unexported settings Activity via adb."
    "Manual step completion and log review must be recorded separately."
    "Crash buffer may contain events from before this run; timestamps must be checked."
    "Logs may contain private data; redact before sharing."
    "No package data, source rules, permissions or system logs were cleared."
)
$notes | Set-Content -Path "$prefix-summary.txt" -Encoding UTF8
Write-Host "Evidence saved locally under $OutputDirectory."
Write-Host "Inspect crash log timestamps, source data and manual pass/fail notes before any acceptance claim."
