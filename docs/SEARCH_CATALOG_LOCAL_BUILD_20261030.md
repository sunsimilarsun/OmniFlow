# Search 一键目录本地构建与检查（2026-10-30）

本轮将一键目录分支 `c9cdc2562e1cb0c6cf14de304800af3a55e59267` 正常合入上一已交付的 `d7e2e052`，在独立分支 `codex/search-catalog-build-20261030` 检查、修复并交付。保留此前确认草稿恢复、幂等保存、测试与构建报告，避免直接使用旧基线目录分支带来的功能和版本回退。

当前版本为 `0.1.2-p0+3`。本轮未合并 main、未删除来源分支、未触发 GitHub Actions；最终源码提交与构建输入哈希见交付附件 `build-info.json`。

## 范围和入口

Search → 设置 → 快速添加 → **从入口目录点击添加（推荐）**。

目录包含网页搜索来源、本机公开应用启动入口，以及三个需要用户试运行并明确确认的微信/支付宝功能候选。处理器存在不代表功能可用；社区 URI 未经过本轮目标 App 实测。原 `ACTION_CREATE_SHORTCUT` 用户选择模式、联系人搜索及高级手动添加仍保留。

## 本轮修复与检查

- 整合新目录与上一轮修复历史，版本从 `0.1.1-p0+2` 递增为 `0.1.2-p0+3`。
- 原边界测试只认识两个 Activity，首次 Python 检查失败。更新为主入口、设置和目录三者，并严格断言只有主入口 exported，设置和目录保持私有；权限、服务、Provider 等边界未放宽。
- 目录试运行确认框保留待确认入口，旋转重建时重新检查并显示确认，不自动添加；明确取消或保存成功后才清除状态，避免重复弹窗。
- 目录通过 Store 单个同步更新方法执行重读、去重、限量、追加和提交，消除目录自身读写间隙；失败后回读刷新按钮。**设置页既有全列表保存语义未改变，不宣称所有跨页面冲突均已解决。**
- Activity 销毁时允许已明确提交的目录保存继续完成，不主动中断任务。

这些生命周期和保存路径经过源码审查与实际编译。现有 JUnit 主要验证模板、去重、搜索、目标绑定、保存 ID、查询和权限策略；没有进行 Activity 仪器化或真实存储故障测试。

## 实际验证

使用 JDK17.0.20.1、Gradle8.13、AGP8.13.2、Kotlin2.3.0、SDK36 / Build Tools35.0.0，从根目录运行 `scripts/build_search.ps1`，执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon`。

| 检查 | 结果 |
| --- | --- |
| 初次整合版本 Gradle | PASS，63 秒 |
| 修复后的最终 Gradle | PASS，53 秒 |
| 原生 JUnit | 39/39，0 失败/错误/跳过 |
| Python 独立边界 | 最终 6/6；初始失败日志保留 |
| Android Lint | 0 错误、13 警告，未屏蔽 |
| APK 安装身份、版本、SDK、v2 签名 | PASS，校验明细随包保存 |
| 实际 DEX/资源边界 | 校验目录及选择器实现，无 Flutter/Core 宿主/ZIP/其他业务模块实现 |
| 手机/模拟器安装与功能 | NOT RUN，ADB 没有连接设备 |
| 根 Flutter/其他八个独立应用 | NOT RUN |
| GitHub Actions | 未调用，附件来自本地构建 |

13 条 Lint 警告仍包含资源名称查询、图标/布局工具、备份规则及国际化等项目，不表示零问题。

## 产物与证据

- APK：`OmniFlow-Search-0.1.2-p0-debug.apk`。
- 包名 `dev.omniflow.search`；versionName `0.1.2-p0` / versionCode `3`；minSdk24 / targetSdk36。
- 大小：1,272,866 字节。
- SHA-256：`c5f4b406b4492104bad0f8faaad1bc257d3fec2bc651be1da21ae4fa6ab2c5ee`。
- 使用原 Search 本地 Debug 测试证书，SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`；不是生产签名。
- 交付目录：`D:/Android/Builds/OmniFlow-search-catalog-recheck-20261030/`，保存构建、JUnit、Lint、签名、DEX、源码指纹与服务端上传核验记录。

源码分支与测试预发布标签绑定同一提交；APK、校验文件、build-info、验证说明及签名记录均逐项核对服务器大小和摘要。Release 附件不适用 Actions 工件保留期。

仍需真实设备验证目录添加、目标 App 试运行、确认框旋转、并发添加、保存中重建、搜索/启动/删除、权限、升级、IME/模糊与性能。目录中的社区候选不能用本地编译或处理器查询结果代替目标 App 的实际功能验收。
