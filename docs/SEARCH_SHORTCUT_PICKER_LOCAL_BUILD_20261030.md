# Search 快捷方式选择器本地构建（2026-10-30）

本轮基于 `feature/search-app-shortcut-picker-20261030` 的 `39d75b0002ed7b97999179a00b77d78f0cffdfd9`，保留此前 `660049ed` 的联系人、固定 Deep Link 和公开 Activity 修复，完成本地编译、确认状态恢复修复及测试包交付。源码上传到独立分支 `codex/search-shortcut-build-20261030`；最终提交及逐文件构建输入 SHA 由附件 `build-info.json` 绑定。

另一条 `feature/search-deeplink-shortcuts-20261030` 是并行设计，不属于本次选择器的必经后续，继续保留。本轮没有合并 main、删除分支或触发 GitHub Actions。

## 新增入口和使用范围

Search → 设置 → **从应用选择快捷方式（无需默认桌面）** → 选择目标应用公开的创建入口 → 在目标应用选择功能 → 返回 Search 确认名称并保存 → 搜索名称并点击。

使用公开 `ACTION_CREATE_SHORTCUT`，不改变默认桌面，不使用无障碍、Root 或 Shizuku。仅能导入目标 App 返回的、安全且可无损序列化的可执行 Intent；现代 Launcher 专用结果、某些没有 action 的显式 Intent 或未公开创建入口的应用可能不受支持。没有把此模式称为自动读取所有动态/固定系统快捷方式。

已选入口保存在 Search 私有记录，不进入搜索规则 JSON；卸载 Search 会删除这些记录。联系人仍需用户主动开启并授权。其余八个独立应用不参与本轮构建。

## 本轮修复

原选择器已能保存“离开 Search 进入目标 App”期间的来源信息，但返回后的确认草稿只存在于局部对话框。此时旋转或进程重建会丢失所选入口与编辑名称。

- 将确认草稿、名称、稳定保存 ID 和提交状态纳入 Activity 保存状态；恢复前重新校验，恢复只显示确认框，不自动写入。
- 保存中旋转后保留原名称，用户可显式核对或重试同一保存 ID。同 ID 同内容返回原记录；变更名称、目标包或 Intent 会被拒绝，避免重复新增或替换目标。
- 已确认的后台写入允许完成；每次持久化保留真实写入回执，失败或回执丢失后的重试重新落盘。
- 成功或关闭确认框后清理草稿；保存进行时防止重复点击。
- 版本从 `0.1.0-p0+1` 递增为 `0.1.1-p0+2`，便于手机识别更新。

新增两项纯 JUnit 回归覆盖保存 ID 的重复与冲突分支。**未执行 Activity 仪器化、真实 Intent 往返、旋转或设备存储故障测试**，不以策略测试替代这些场景的验收。

## 实际验证

JDK 17.0.20.1、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0、SDK API 36 / Build Tools 35.0.0。

运行 `scripts/build_search.ps1`，执行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug --no-daemon`。初始源码构建成功；完成本轮修复和版本调整后再次构建成功（61 秒）。

| 检查 | 结果 |
| --- | --- |
| 原生 JUnit | 33/33，0 失败/错误/跳过 |
| Python 独立 Search 边界 | 6/6 |
| Android Lint | 0 错误、13 警告，未屏蔽 |
| Debug APK | PASS |
| APK 安装身份/版本/SDK/v2 签名 | PASS，详情随包保存 |
| 实际 DEX 与资源边界 | 校验 Search 入口及新选择器类，无 Flutter/Core 宿主/ZIP/其他业务模块实现 |
| 真机/模拟器安装与功能 | NOT RUN，ADB 无连接设备 |
| 根 Flutter/其他独立应用 | NOT RUN |
| GitHub Actions | 未调用；使用本地构建附件 |

保留原有国际化、图标/布局工具、资源名称查询和备份规则等 Lint 警告，没有将警告当作零问题。完整报告、JUnit XML、构建日志和验包明细在交付目录中。

## 产物

- 文件：`OmniFlow-Search-0.1.1-p0-debug.apk`。
- 包名：`dev.omniflow.search`；版本 `0.1.1-p0+2`；minSdk 24 / targetSdk 36。
- 大小：1,056,477 字节。
- SHA-256：`bef37799f5f219bd8e9cb052a4171bc4c4808c494fe944682c99dd3135e7cbc7`。
- 使用原 Search 本地 Debug 测试证书，证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`；不是生产签名。
- 本地交付目录：`D:/Android/Builds/OmniFlow-search-shortcut-picker-20261030/`。

GitHub 源码分支和测试预发布标签均绑定实际受测源码，附件逐项核对服务端大小与 SHA-256。Release 附件来自本地构建，不是 Actions 工件。

仍需在实际公开创建接口的目标 App 上验证选择、取消、确认编辑、旋转/重建、保存重试、中文搜索、点击启动与删除；并验证只返回 Launcher 专用结果、目标卸载或入口失效时的提示。API 24—36、多 ROM、权限、IME/模糊、升级和性能仍需设备验收。
