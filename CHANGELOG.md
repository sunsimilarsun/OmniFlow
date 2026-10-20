## v0.2.1 (2026-10-20)

- 新增使用系统保护绑定权限的 Android AccessibilityService，限制屏幕读取与手势能力。
- 新增应用内设置入口、手动授权跳转、注册与启用状态显示。
- 修改 Windows/Linux 原生工程初始化脚本，并增加 CI Manifest 配置检查。
- 无障碍服务仅注册与检测：不实现界面自动化。

# Changelog

## 0.2.0-alpha
- SearchEvo ZIP 搜索配置预览与选择性导入（仅本地，保留现有规则）。
- 原生 URI Scheme、自定义前缀可留空、显式 Activity 启动（无查询词）。
- 旧版 JSON Schema v1 兼容，新版 Schema v2。
- 重复规则标记；外部 Intent URI 默认不执行；无自动回退。

# Changelog

## 0.1.0-prototype — 2026-10-20

- 新增搜索框、快捷栏、规则编辑与排序、前缀解析。
- 新增规则 JSON 仓库与剪贴板导入导出。
- 新增 Android MethodChannel 的应用查询与指定包名 URL 启动。
- 新增纯 Dart 路由单元测试、初始化脚本与验收文档。
- **验收状态：源码静态检查阶段，尚未编译/真机测试。**
