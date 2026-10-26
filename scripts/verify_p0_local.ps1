# OmniFlow P0 verification on Windows PowerShell 5.1+.
# Does not install APKs, delete app data, or publish releases.
# Run: powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1
param([switch]$SkipBuild, [string]$ExpectedBranch = '')

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$logDir = Join-Path $root 'measurements\p0-local'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$log = Join-Path $logDir 'verification.log'
$transcribing = $false

function Invoke-Step {
    param([string]$Name, [scriptblock]$Command)
    Write-Host ''
    Write-Host ('========== ' + $Name + ' ==========') -ForegroundColor Cyan
    & $Command
    if ($LASTEXITCODE -ne 0) {
        throw ('P0 CHECK FAILED: ' + $Name + ' (exit code ' + $LASTEXITCODE + ')')
    }
}

function Invoke-Python {
    param([string[]]$Arguments)
    if ($script:usePyLauncher) { & py -3 @Arguments }
    else { & python @Arguments }
}

foreach ($command in @('git', 'flutter', 'java', 'node')) {
    if (-not (Get-Command $command -ErrorAction SilentlyContinue)) {
        throw ('Required command not found in PATH: ' + $command)
    }
}
$usePyLauncher = [bool](Get-Command py -ErrorAction SilentlyContinue)
if (-not $usePyLauncher -and -not (Get-Command python -ErrorAction SilentlyContinue)) {
    throw 'Python 3 not found. Install Python 3 and enable the py launcher or python PATH.'
}

Push-Location $root
try {
    $head = (& git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Unable to read Git revision' }
    $branch = (& git branch --show-current).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Unable to read Git branch' }
    if ($ExpectedBranch -and $branch -ne $ExpectedBranch) {
        throw ('Wrong branch: ' + $branch + '. Expected: ' + $ExpectedBranch)
    }

    # Python 3.14 on Windows may otherwise read UTF-8 Kotlin/Markdown as GBK.
    # Keep this setting local to the verifier process.
    $env:PYTHONUTF8 = '1'

    Start-Transcript -Path $log -Force | Out-Null
    $transcribing = $true
    Write-Host ('P0 branch: ' + $branch)
    Write-Host ('P0 commit: ' + $head)
    Write-Host ('P0 report: ' + $log)
    Write-Host 'Profile builds require separate worktree (see docs/P0_LOCAL_WINDOWS_20261023.md).'

    Invoke-Step 'Flutter version' { & flutter --version }
    Invoke-Step 'Android toolchain diagnostic' { & flutter doctor -v }
    Invoke-Step 'Java version' { & java -version }
    Invoke-Step 'Python version' { Invoke-Python @('--version') }
    Invoke-Step 'Node version' { & node --version }
    Invoke-Step 'Check Windows PowerShell source encoding' {
        Invoke-Python @('-m', 'unittest', 'discover', '-s', 'tools', '-p', 'test_windows_powershell_scripts.py', '-v')
    }
    Invoke-Step 'Check explicit UTF-8 source file reads' {
        Invoke-Python @('-m', 'unittest', 'discover', '-s', 'tools', '-p', 'test_explicit_utf8_source_io.py', '-v')
    }
    Invoke-Step 'Parse Windows bootstrap before executing it' {
        $tokens = $null
        $parseErrors = $null
        [System.Management.Automation.Language.Parser]::ParseFile(
            (Join-Path $root 'scripts\bootstrap.ps1'), [ref]$tokens, [ref]$parseErrors
        ) | Out-Null
        if ($parseErrors.Count -gt 0) { throw ('Bootstrap parser error: ' + $parseErrors[0].Message) }
    }
    Invoke-Step 'Bootstrap native Android host (no device changes)' {
        # Child process propagates parse/runtime failures through LASTEXITCODE.
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'scripts\bootstrap.ps1')
    }
    Invoke-Step 'P0 storage/HLS structural guard' {
        Invoke-Python @('tools/verify_media_b42.py')
    }
    Invoke-Step 'P0 range overlap structural guard' {
        Invoke-Python @('tools/verify_media_b42b.py')
    }
    Invoke-Step 'P0 saved-media reuse structural guard' {
        Invoke-Python @('tools/verify_saved_media_reuse.py')
    }
    Invoke-Step 'All Python unit/structure tests' {
        Invoke-Python @('-m', 'unittest', 'discover', '-s', 'tools', '-p', 'test_*.py', '-v')
    }
    Invoke-Step 'Kotlin/JVM Android tests' {
        Push-Location (Join-Path $root 'android')
        try { & '.\gradlew.bat' ':app:testDebugUnitTest' '--no-daemon' }
        finally { Pop-Location }
    }
    Invoke-Step 'Flutter analyze' { & flutter analyze --no-fatal-infos }
    Invoke-Step 'Flutter tests' { & flutter test }

    if (-not $SkipBuild) {
        Invoke-Step 'Build debug APK (no installation)' { & flutter build apk --debug }
        $apk = Join-Path $root 'build\app\outputs\flutter-apk\app-debug.apk'
        if (-not (Test-Path $apk)) { throw ('Debug APK not found: ' + $apk) }
        $hash = (Get-FileHash -Algorithm SHA256 -Path $apk).Hash
        $report = Join-Path $logDir 'build-result.txt'
        @(
            ('branch=' + $branch),
            ('commit=' + $head),
            ('apk=' + $apk),
            ('sha256=' + $hash),
            'tests=passed',
            'device_upgrade=not_verified',
            'profile=not_built'
        ) | Set-Content -Path $report -Encoding UTF8
        Write-Host ('BUILD PASSED - APK: ' + $apk) -ForegroundColor Green
        Write-Host ('SHA-256: ' + $hash)
        Write-Host ('Report: ' + $report)
    } else {
        Write-Host 'Unit checks passed; APK build intentionally skipped.' -ForegroundColor Yellow
    }
} finally {
    if ($transcribing) { Stop-Transcript | Out-Null }
    Pop-Location
}
