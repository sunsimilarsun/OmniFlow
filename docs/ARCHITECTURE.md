# 技术架构与数据模型

## 单体模块化（v0.1）

```text
lib/main.dart                      Flutter MaterialApp
lib/src/pages/home_page.dart       首页、搜索交互、调度、错误弹窗
lib/src/pages/rule_editor_page.dart 规则编辑、Android App 选择
lib/src/pages/rule_manager_page.dart 管理、排序、删除
lib/src/pages/browser_page.dart    简易 WebView
lib/src/models/route_rule.dart     规则模型/字段约束
lib/src/services/route_engine.dart 纯 Dart 路由解析
lib/src/services/route_repository.dart JSON 规则仓库
lib/src/services/android_router.dart  Android MethodChannel 门面
native/android/MainActivity.kt     Android 查询/启动执行器
```

未来可拆分为 `packages/app_router`、`packages/android_interaction`、`packages/browser_core`，本轮不早拆分独立发布包。

## RouteRule schema v1

```json
{
  "schemaVersion": 1,
  "rules": [
    {
      "id": "google",
      "name": "Google",
      "alias": "g",
      "urlTemplate": "https://www.google.com/search?q={query}",
      "mode": "specifiedApp",
      "packageName": "com.android.chrome",
      "iconKey": "globe",
      "enabled": true
    }
  ]
}
```

- `id` 规则稳定标识；编辑时不变；新增规则生成本地 ID。
- `alias` 在同一集合中忽略大小写后唯一；支持字母、数字、`_`、`-`（1—20 字符）。
- `mode`: `system | specifiedApp | internalBrowser`。
- `specifiedApp` 必须有包名，其他两种模式不使用包名。
- `urlTemplate` 只支持 `http(s)`，必须包含 `{query}`；支持一条模板出现多次。
- `iconKey` 为本地预置图标键；不接受任意网络图片。
- 最多 100 条配置，导入最多 256KB；导入时必须满足字段合法性、无重复 ID、无重复 Alias。
- `SharedPreferencesAsync` 仅用于 v0.1 非敏感配置；未来动作/历史数据库可以迁入 Drift/SQLite，并编写 Schema 迁移。

## 分层约束

1. UI 不直接拼装 Android Intent。
2. RouteEngine 不依赖 Flutter 插件和 Android 平台：纯 Dart 可测试。
3. AndroidRouter 只接受完成拼装的最终 HTTP(S) URL 与可选包名，返回启动确认/异常。
4. `startActivity` 失败后直接报错；没有任何隐式 fallback executor。
5. Android 获取 Apps 的功能与 Android 启动 App 的功能分离。可见应用列表并不等于 Android 能打开的全部目标集合。
6. 未来 AI 通过 CapabilityRegistry/ActionExecutor 调用 Router，但必须单独加入 AI 内部授权校验；当前无 AI 权限升级或自动化逻辑。

## 可预见的局限

- 使用 Launcher 应用列表做选择器会漏掉没有启动入口的 URL Handler。
- 当前只提供“系统默认/包名指定/内部浏览器”，不暴露 Activity class 或 Intent Extras。
- 默认快捷规则不绑定 B站/知乎 App；用户应自行测试规则对应的 URL 和目标 App。
- 创建 WebView 页面只用于路由验证；它不是带多标签、嗅探与广告过滤的浏览器基础设施。
