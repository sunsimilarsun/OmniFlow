# Windows PowerShell: generate/sync native Android host and optional AccessibilityService.
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not (Get-Command flutter -ErrorAction SilentlyContinue)) {
  throw '未找到 flutter。请先安装 Flutter SDK，并将 flutter/bin 加入 PATH。'
}
$android = Join-Path $project 'android'
if (-not (Test-Path $android)) {
  $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('omniflow_' + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $tmp | Out-Null
  try {
    $staging = Join-Path $tmp 'omniflow'
    & flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow $staging
    if ($LASTEXITCODE -ne 0) { throw 'flutter create 执行失败' }
    Copy-Item -Path (Join-Path $staging 'android') -Destination $android -Recurse
    if (Test-Path (Join-Path $staging '.metadata')) {
      Copy-Item (Join-Path $staging '.metadata') (Join-Path $project '.metadata')
    }
  } finally { if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force } }
}
$main = Join-Path $android 'app/src/main'
$kotlin = Join-Path $main 'kotlin/dev/omniflow/omniflow'
$xml = Join-Path $main 'res/xml'
$values = Join-Path $main 'res/values'
foreach ($folder in @($kotlin,$xml,$values)) { New-Item -ItemType Directory -Force -Path $folder | Out-Null }
Copy-Item (Join-Path $project 'native/android/MainActivity.kt') (Join-Path $kotlin 'MainActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/SystemSearchBridge.kt') (Join-Path $kotlin 'SystemSearchBridge.kt') -Force
Copy-Item (Join-Path $project 'native/android/OmniFlowAccessibilityService.kt') (Join-Path $kotlin 'OmniFlowAccessibilityService.kt') -Force
Copy-Item (Join-Path $project 'native/android/res/xml/omniflow_accessibility_service.xml') (Join-Path $xml 'omniflow_accessibility_service.xml') -Force
Copy-Item (Join-Path $project 'native/android/res/values/omniflow_accessibility_strings.xml') (Join-Path $values 'omniflow_accessibility_strings.xml') -Force
Copy-Item (Join-Path $project 'native/android/res/values/omniflow_glass_theme.xml') (Join-Path $values 'omniflow_glass_theme.xml') -Force
$manifest = Join-Path $main 'AndroidManifest.xml'
$raw = Get-Content -Path $manifest -Raw -Encoding UTF8
if (-not $raw.Contains('<application') -or -not $raw.Contains('</application>')) {
  throw 'AndroidManifest application 元素缺失'
}
foreach ($permission in @('android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR')) {
  if (-not $raw.Contains($permission)) {
    $raw = $raw.Replace('<application', '    <uses-permission android:name="' + $permission + '" />' + "`r`n    <application")
  }
}
if (-not $raw.Contains('android.permission.INTERNET')) {
  $raw = $raw.Replace('<application', '    <uses-permission android:name="android.permission.INTERNET" />' + "`r`n    <application")
}
if (-not $raw.Substring(0,$raw.IndexOf('<application')).Contains('android.intent.category.LAUNCHER')) {
  $queries = @'
    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
'@
  $raw = $raw.Replace('<application', "$queries`r`n    <application")
}
if (-not $raw.Contains('android:name=".OmniFlowAccessibilityService"')) {
  $service = @'
        <service
            android:name=".OmniFlowAccessibilityService"
            android:label="@string/omniflow_accessibility_label"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/omniflow_accessibility_service" />
        </service>
'@
  $raw = $raw.Replace('</application>', "$service`r`n    </application>")
}
$raw = $raw.Replace('android:resource="@style/NormalTheme"', 'android:resource="@style/OmniFlowGlassTheme"')
$raw = $raw.Replace('android:theme="@style/LaunchTheme"', 'android:theme="@style/OmniFlowGlassLaunchTheme"')
if (-not $raw.Contains('android:resource="@style/OmniFlowGlassTheme"')) {
  throw 'Flutter NormalTheme 元数据缺失'
}
if (-not $raw.Contains('android:theme="@style/OmniFlowGlassLaunchTheme"')) {
  throw 'Android Activity 透明启动主题缺失'
}
[System.IO.File]::WriteAllText($manifest, $raw, [System.Text.UTF8Encoding]::new($false))
Push-Location $project
try {
  & flutter pub get
  if ($LASTEXITCODE -ne 0) { throw 'flutter pub get 执行失败' }
  Write-Host 'OmniFlow v0.3.0：本机搜索、权限声明、透明布局已同步。'
} finally { Pop-Location }
