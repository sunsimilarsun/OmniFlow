# Android 路由 MethodChannel 协议 v0.1

> **历史范围说明（2026-10-28）**：以下保留对应日期/版本的设计或状态，不作为当前功能、基线与排期。当前B10 `7018c90` 的全工程规划见[ROADMAP](ROADMAP.md)，现有架构及目标契约见[ARCHITECTURE](ARCHITECTURE.md)。若与旧文中的“当前/未来/未实现”或旧分支顺序冲突，以实际源码和当前路线为准。

Channel：`dev.omniflow/router`

## 1. getLaunchableApps

```text
Flutter: invokeMethod<List<dynamic>>('getLaunchableApps')
Android: PackageManager.queryIntentActivities(ACTION_MAIN + CATEGORY_LAUNCHER)
```

成功示例：

```json
[{"label":"Chrome","packageName":"com.android.chrome"}]
```

注意：受 Android 包可见性规则限制，结果不一定包含所有安装的 App。选择列表不按 URL 处理能力过滤：即使用户选错，也允许指定，打开失败时报错。App 标签显示由系统返回，包名作为实际执行标识。

## 2. openUrl

```json
{
  "url": "https://www.google.com/search?q=math",
  "packageName": "com.android.chrome"
}
```

- `packageName` 可省略/为 `null`：系统默认启动方式。
- 有包名时：`Intent(ACTION_VIEW, uri).setPackage(packageName)`。
- 成功响应：`{"status":"launched"}`，仅表示 `startActivity` 没有抛出异常。
- 仅接受 HTTP/HTTPS 并验证主机名。

### 错误协议

| code | 含义 | UI 展现 |
|---|---|---|
| `INVALID_URL` | URL 为空或不合法 | 修正 URL |
| `NO_HANDLER` | 找不到可处理 URL 的 Activity | 目标可能不存在或不兼容 |
| `SECURITY` | Android 拒绝启动 | 显示拒绝错误 |
| `LAUNCH_FAILED` | 其他启动异常 | 显示原因和错误码 |
| `APP_LIST_FAILED` | App 查询失败 | 提示重试 |

**禁止：**在 AndroidRouter 与 Kotlin MainActivity 自动降级至其他浏览器/包名；也不做不可靠的预先 `resolveActivity` 断言。通过真实 `startActivity` 捕捉可检测异常即可。

## 3. Android Manifest

初始化脚本添加：

```xml
<uses-permission android:name="android.permission.INTERNET" />
<queries>
  <intent>
    <action android:name="android.intent.action.MAIN" />
    <category android:name="android.intent.category.LAUNCHER" />
  </intent>
</queries>
```

不申请 `QUERY_ALL_PACKAGES`、联系人、文件、通知、无障碍权限。需要更多发现能力时，后续单独说明权限和应用商店分发要求。
