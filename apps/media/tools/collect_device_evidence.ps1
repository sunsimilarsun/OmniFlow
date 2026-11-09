param(
    [string]$Adb = 'adb',
    [string]$Output = 'evidence/local/device',
    [string]$Package = 'dev.omniflow.media'
)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force -Path $Output | Out-Null
$Output = [IO.Path]::GetFullPath($Output)
& $Adb get-state
if ($LASTEXITCODE -ne 0) { throw 'Connect an authorized Android device before collecting real evidence.' }
& $Adb shell getprop ro.build.version.sdk | Set-Content (Join-Path $Output 'android-sdk.txt')
& $Adb shell dumpsys package $Package | Set-Content (Join-Path $Output 'package.txt')
& $Adb shell dumpsys meminfo $Package | Set-Content (Join-Path $Output 'memory.txt')
& $Adb shell dumpsys gfxinfo $Package framestats | Set-Content (Join-Path $Output 'frames.txt')
& $Adb logcat -d -v threadtime 'OmniFlowMediaPerf:I' '*:S' | Set-Content (Join-Path $Output 'startup-first-frame.txt')
# Only framework status and explicit timing logs are collected. Do not export raw
# signed source URLs, DownloadIndex, full application logcat, cookies or user media.
Write-Host "Collected observed device evidence: $Output"
Write-Host 'Empty timing output is NOT a measurement. entry_layout_ms is activity-to-layout; first_frame_ms starts at selecting a source. Record fixture stats and UI task states separately.'
