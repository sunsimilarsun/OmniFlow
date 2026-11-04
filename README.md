# OmniFlow

Android 本地优先工具应用系列：Search、Browser、Media、Notes、Todo、RSS、AI、Home、Actions。九个独立APK，各自拥有安装身份、数据与生命周期，没有必装Core/Search宿主。

**当前唯一优先开发：OmniFlow Search。** 原生Kotlin工程 `apps/search/`，安装身份 `dev.omniflow.search`。其他八个独立应用保留规划及接口约定，不以历史模块/ZIP成果冒充独立交付。

## 当前文档入口

- [产品文档总入口 v1.1](docs/product/README.md)：统一产品、UI、权限、状态及验收口径。
- [产品总纲](docs/product/PRODUCT_OVERVIEW.md)、[Search PRD](docs/product/SEARCH_PRD.md)。
- [功能状态与证据](docs/product/SEARCH_STATUS.md)：基线 `e8124b2` / Search `0.25.4-dev+18`，测试与真机证据分开。
- [执行路线与验收](docs/product/SEARCH_ACCEPTANCE.md)：保留S0—S6及未完成的P0。
- [工程与构建入口](apps/search/README.md)、[架构入口](docs/ARCHITECTURE.md)。

文档整合不改变业务代码或应用版本。[文档登记](docs/product/DOCUMENT_REGISTER.md)说明旧规格与历史报告的用途。旧Core数据不自动迁移或清理；已创建的独立Search配置必须在升级时保护。

本地构建使用 `scripts/build_search.ps1` / `scripts/build_search.sh`；优化测试包使用 `scripts/build_search_performance.ps1`。命令存在不代表本轮已执行。GitHub Actions必须逐次明确授权，见[AGENTS.md](AGENTS.md)。

[整合前README完整快照](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/README.md)。
