# Windows PowerShell: generates the Flutter Android host with the user's installed SDK.
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not (Get-Command flutter -ErrorAction SilentlyContinue)) {
  throw '未找到 flutter。请先安装 Flutter SDK，并将 flutter/bin 加入 PATH。'
}
if (Test-Path (Join-Path $project 'android')) {
  Write-Host 'android/ 已存在：不覆盖原有原生工程。请直接运行 flutter pub get。'
  exit 0
}
$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('omniflow_' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
  $staging = Join-Path $tmp 'omniflow'
  & flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow $staging
  if ($LASTEXITCODE -ne 0) { throw 'flutter create 执行失败' }
  Copy-Item -Path (Join-Path $staging 'android') -Destination (Join-Path $project 'android') -Recurse
  if (Test-Path (Join-Path $staging '.metadata')) {
    Copy-Item (Join-Path $staging '.metadata') (Join-Path $project '.metadata')
  }
  $src = Join-Path $project 'native/android/MainActivity.kt'
  $dest = Join-Path $project 'android/app/src/main/kotlin/dev/omniflow/omniflow/MainActivity.kt'
  New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
  Copy-Item $src $dest -Force
  $manifest = Join-Path $project 'android/app/src/main/AndroidManifest.xml'
  $raw = Get-Content -Path $manifest -Raw -Encoding UTF8
  $add = @'
    <uses-permission android:name="android.permission.INTERNET" />
    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
'@
  if (-not $raw.Contains('<application')) { throw '无法在 AndroidManifest 中定位 application 元素' }
  $raw = $raw.Replace('<application', "$add`r`n    <application")
  [System.IO.File]::WriteAllText($manifest, $raw, [System.Text.UTF8Encoding]::new($false))
  Push-Location $project
  try {
    & flutter pub get
    if ($LASTEXITCODE -ne 0) { throw 'flutter pub get 执行失败，请检查网络或依赖版本' }
    Write-Host '工程初始化完成：flutter run -d <Android设备ID>'
  } finally { Pop-Location }
} finally {
  if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
}
