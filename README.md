> **MZ0 Media ZIP 开发阶段（2026-10-29）**：已增加 Core/Media 类型化 ZIP 宿主 ABI、源码归属与两平台 Host 同步、独立 Core+Media Release AAR 构建及类别隔离检查；另增加 Core ARM64 Release + Browser ZIP 同签名构建与产物核验脚本。**Media ZIP 目前仍不可安装/播放**，尚缺 Media3 的 Activity/Service 固定宿主及资源/DEX 封装；本轮未运行 Android/Flutter Release 真编译或真机。见 [MZ0 交接](docs/MEDIA_ZIP_STAGE_M0_20261029.md)。未触发 Actions，未合 main。

# OmniFlow

Android 本地优先的信息助手。Core 负责搜索与路由，业务能力按模块提供。**业务模块只通过同签名 ZIP 安装；APK 模块安装方式已删除。** Core 应用本身仍通过 APK 安装。

当前候选：Core `0.3.1+10` + Browser ZIP v1。沿用现有浏览器与订阅管理功能，Core 使用固定宿主加载已验证 ZIP。Z1 probe 仍保留为独立诊断，不与浏览器登记混用。其他模块 ZIP 待后续交付。

- [ZIP 唯一交付与浏览器说明](docs/ZIP_ONLY_BROWSER_20261029.md)：当前实现、安装/更新/回退、构建和验证边界。
- [当前架构](docs/ARCHITECTURE.md)、[实施路线](docs/ROADMAP.md)、[产品功能设计](docs/PRODUCT_IMPLEMENTATION_PLAN_20261029.md)。
- [GitHub Actions 约束](AGENTS.md)：逐次批准；本轮仅本地构建，不触发 Actions、不合 main。

使用顺序：安装新 Core → 模块中心 → 浏览器「安装 ZIP」→ 选择配套签名 Browser ZIP →「打开」。已安装后「管理 ZIP」用于更新、验证或回退；更新后关闭旧浏览器页再重新打开。

本地构建入口 `scripts/build_browser_zip.ps1`。测试和签名校验不替代真机联网、ART 动态加载、后台和站点兼容验收。旧 Split 记录保留在历史文档中，不再作为安装方案。
