# OmniFlow

Android 本地优先的信息助手。Core 负责搜索与路由，业务能力按模块提供。**业务模块只通过同签名 ZIP 安装；APK 模块安装方式已删除。** Core 应用本身仍通过 APK 安装。

当前候选：Core `0.3.5+14` + Browser ZIP v1。原生搜索提供玻璃页面、菜单、应用/联系人/快捷方式/日程/设置/计算及来源图标配置，保留 Core 13 的 ZIP 兼容修复。Z1 probe 仍保留为独立诊断，不与浏览器登记混用。其他模块 ZIP 待后续交付。

- [Core 14 原生综合搜索](docs/SEARCH_SURFACE_20261030.md)：搜索范围、图标与玻璃界面，以及性能和设备验收边界。
- [Core 13 浏览器兼容修复](docs/CORE_BROWSER_COMPATIBILITY_20261029.md)：压缩规则修复和实际二进制回归。
- [Core 职责、优化构建与验收](docs/CORE_BASELINE_20261029.md)：基座收口范围和设备验证边界。
- [ZIP 唯一交付与浏览器说明](docs/ZIP_ONLY_BROWSER_20261029.md)：当前实现、安装/更新/回退、构建和验证边界。
- [当前架构](docs/ARCHITECTURE.md)、[实施路线](docs/ROADMAP.md)、[产品功能设计](docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md)。
- [GitHub Actions 约束](AGENTS.md)：逐次批准；本轮仅本地构建，不触发 Actions、不合 main。

使用顺序：安装新 Core → 模块中心 → 浏览器「安装 ZIP」→ 选择配套签名 Browser ZIP →「打开」。已安装后「管理 ZIP」用于更新、验证或回退；更新后关闭旧浏览器页再重新打开。

Core 优化构建入口 `scripts/build_core_only.ps1`，默认 ARM64 Release 测试签名；浏览器 ZIP 构建入口 `scripts/build_browser_zip.ps1`。测试和签名校验不替代真机联网、ART 动态加载、后台和站点兼容验收。旧 Split 记录保留在历史文档中，不再作为安装方案。
