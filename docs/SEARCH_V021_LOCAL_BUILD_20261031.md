# Search v0.21 本地构建与升级修复（2026-10-31）

初始基线为 `feature/search-v021-direct-sources-ui-20261030` 的 `6279705d37ec76c8ff7f6c14733e8c5b152c315d`；构建期间远端更新至 `531abcef4535db61491e36c7eda8135731394b9f`，本轮正常合入其搜索来源校验、应用选择和标签修复后重新编译。本轮只构建独立 `apps/search`；本地 Debug 构建及自动检查通过，设备验收 NOT RUN。未调用 GitHub Actions。

## 本轮修复

- Android 版本改为 `0.21.0` / versionCode `4`，避免基线回退至 `0.1.0-p0+1` 后无法覆盖此前 `+3` 测试包；包名仍为 `dev.omniflow.search`。
- 读取旧 `appSearch` 规则时，保留原 ID、名称、目标包和组件，转换为新 `app_search/public_activity` 结构；不在读取时改写磁盘。旧固定 `deepLink` 规则继续校验、展示、编辑和执行，避免一条旧规则导致整份配置加载失败。
- 固定 Deep Link 和 `open_only` 可作为本机快捷结果检索，不进入搜索 Dock。旧结果绑定完整规则快照；目标 URI、包、组件、类型等改变后需重新检索，不能沿用旧卡片跳往新目标。
- 所有应用内搜索接入方式共用 ID、名称、别名和图标字段校验。固定链接执行前重验公开目标；失败不自动换应用。
- 恢复此前单汉字联系人/系统快捷方式查询门禁修复，保留单个拉丁字母限制和权限/启用条件。
- 设置页销毁使用 graceful shutdown，使已确认排队的规则/偏好保存继续完成；销毁后的 UI 回调仍被拦截。该生命周期修复经过源码检查和编译，未进行仪器化回归。

新增 `SearchUpgradeCompatibilityTest` 共 8 项，包括真实 JSON 解码/重编码、混合旧规则保留、危险配置拒绝、旧卡片失效和单汉字门禁。`org.json:json` 仅用于 JVM 测试，实际 APK DEX 没有打包其实现；没有启用返回默认值来绕过 Android mock。

## 验证结果

环境：JDK 17.0.20.1、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0、Android SDK 36。

运行 `scripts/build_search.ps1`，包含 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。最终构建用时 1m11s。

| 项目 | 实际结果 |
| --- | --- |
| Debug APK | PASS |
| JUnit | 40/40，0 失败/错误/跳过 |
| Python 独立 Search 边界 | 6/6 |
| Lint | 0 错误、17 警告，未屏蔽 |
| 包名、版本、min24/target36 | PASS |
| APK v2 签名 | PASS，与此前本地测试证书一致 |
| DEX/资源隔离 | PASS；无 Flutter、旧 Core 宿主、其他业务或测试 JSON 实现；定义类数量见 build-info |
| 真机/模拟器安装与功能 | NOT RUN；无连接 ADB 设备 |
| 根 Flutter / 其他八个独立应用 | NOT RUN |

首轮 JSON 回归遇到 Android mock 方法不可用，补齐真实的测试 JSON 依赖后通过。失败日志和后续成功日志均保留；没有把首次 APK 生成当作测试全部通过。

## 交付与边界

APK 为 `OmniFlow-Search-0.21.0-debug.apk`，1,229,390 字节；SHA-256：`a8d5b60810b91fbbdb795024ea57122f72414d6b4a2dcde83c4a053ed2338336`。

本地证据目录：`D:/Android/Builds/OmniFlow-search-v021-20261031/`。最终提交、逐文件构建输入哈希、APK 与测试结果由 `build-info.json` 绑定；发布后的 `release-published-verified.json` 记录 GitHub 附件服务端大小、digest 和下载地址。

本轮按 v0.21 直接搜索分支交付，没有合并另一条旧一键目录/快捷方式选择器分支。旧 `ACTION_CREATE_SHORTCUT` 选择器和它单独保存的条目尚未接入这版管理页；本轮未删除其原存储，也没有宣称已迁移这些条目。规则库内的旧应用搜索/固定链接另有上述兼容处理。

APK 使用本地 Debug 测试证书，证书 SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。签名和 versionCode 满足静态升级条件，不代表已完成手机覆盖升级验收。真实第三方搜索协议、联系人/日程 Provider、Shortcut Host 资格、权限撤销、输入法、模糊效果、字体、性能和不同 ROM 均未验收。

源码上传独立 `codex/search-v021-build-20261031` 分支，APK 作为本地构建的 GitHub 测试预发布附件；不改 main，不创建 PR，不运行 Actions。Release 附件不适用 Actions 工件的保留期。
