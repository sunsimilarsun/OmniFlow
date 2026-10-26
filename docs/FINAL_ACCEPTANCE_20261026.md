# OmniFlow 最终整合验收记录（2026-10-26）

源码基线：`38c5197997ee79c8fc69c6c7f5681d1afa660598`，独立分支 `integration/final-acceptance-20261026`，[PR #48](https://github.com/sunsimilarsun/OmniFlow/pull/48)。该树包含 PR #45/#46/#47 以及原 main `024f9be592b02a5307d39f4e8fad547da921857b`。完整历史分支分类见[分支审计](FINAL_BRANCH_AUDIT_20261026.md)。

## 本地工具链与自动检查

- Windows 10 22H2；Flutter 3.35.7（framework `adc9010625`）、Dart 3.9.2；符合 SDK `>=3.9.0 <4.0.0` 与 CI 固定版本。
- Temurin JDK 17.0.20.1+1；Android SDK 平台 35/36、Build Tools 35.0.0、NDK 27.0.12077973；许可证全部接受。没有覆盖原有 Flutter 3.47.7 或修改 Flutter SDK 源码。
- 复用本机工具链，构建脚本仅设置进程环境；doctor 的非标准 Flutter channel、Visual Studio 缺失等提示不阻碍本次 Android 构建。
- PASS：`flutter pub get`、Windows `scripts/bootstrap.ps1`。
- PASS：`flutter analyze --no-fatal-infos`，0 error、0 warning，9 条 info。
- PASS：完整 Flutter 测试 **93 项**，含 RSS 首次路由/弹窗生命周期和邮件 **27 项**模拟测试。
- PASS：完整 Python unittest **74 项**；Windows Manifest 行为测试实际调用 Windows PowerShell，未跳过。
- PASS：14 个 `tools/verify_*.py` 与 `tools/static_check.py`，共 **15 项**结构检查。
- PASS：`:app:testDebugUnitTest`，**66 项**，failure/error/skipped 均为 0。
- PASS：`flutter build apk --debug`，15:41:16—15:43:45 +08:00；目标构建前不存在该 APK，文件时间与成功日志对应。

## 根因修复

1. 三方归并重复的 RSS 页面、仓库和测试，保留媒体质量分支的 TLS、验证后固定 IP、DIRECT 代理、大小/时间/缓存限制，以及本地 RSS 文件夹、已读、OPML 和 DialogRoute 完成后释放控制器的修复。没有修改 v1 数据键或格式。
2. 补足浏览器 `Download` 类型导入，移除重复 worker 清理；没有重建缓存、删除下载或重新实现播放器。
3. Windows bootstrap 补齐 Router HTTP(S) VIEW、Media3 JobScheduler 的 `BIND_JOB_SERVICE` 和启动恢复权限；新建及旧 Host 均幂等迁移，遇到不完整或不安全声明拒绝写入，与 Python Host 语义对照通过。
4. 邮件确认前加提交锁，保护同帧重复点击、确认/发送时卸载及被替换路由；授权尝试前清旧账户状态和 Home 缓存；Outlook 按撤销旧发送同意、保存新凭据、启用新同意的顺序写入。
5. 旧 Flutter Router 组件和 ZIP 工具移到测试夹具，保留原断言，archive 仅作为测试依赖；更新失效的静态契约为当前异步媒体扫描和空间看门狗行为，没有删除安全断言。

## APK

| 项目 | 实测值 |
| --- | --- |
| 本地构建文件 | `build/app/outputs/flutter-apk/app-debug.apk` |
| 独立副本 | `outputs/OmniFlow-Final-Debug.apk`（本地交付工作目录） |
| 大小 | 155,865,570 bytes |
| SHA-256 | `332a42fde0f1aa4a369ee01ccfee9150c9c0799e7272940b6b7a5ad61b4e1d45` |
| 包名 / 版本 | `dev.omniflow.omniflow` / `0.3.0+9` |
| Manifest | aapt 可读取，compileSdk 36、minSdk 24 |
| 签名 | APK Signature Scheme v2 验证通过，Android Debug |
| 证书 SHA-256 | `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713` |

本地 APK 可用于本机安装验证；它不代表已验证的 GitHub Actions 下载交付。

## 设备与未覆盖项

设备：Redmi 22122RK93C / Android 12 / API 31。相同包名和证书，经 `adb install -r` 覆盖安装成功。没有卸载、清除应用数据或降级。安装前后非易变文件与白名单配置摘要一致：原 1 张 RSS 卡、3 篇缓存文章、3 条已读标记和媒体索引保留。原媒体库没有已完成的缓存片段，不能据此宣称验证了旧已下载视频的升级复用。

| 设备项目 | 实际结果与证据口径 |
| --- | --- |
| Router 冷启动与输入法 | 自动读取 PASS：3 次 Android COLD 启动 TotalTime 为 565/531/541 ms，输入框 focused，IME 已显示；这些数值不是 Profile 性能基准 |
| RSS 缓存、重复进入、添加/编辑/OPML 弹窗取消重开 | 用户按清单手测，报告其他项目未发现异常；相关日志没有首条 Flutter EXCEPTION CAUGHT 或 `_dependents.isEmpty`。未把它解释为全部设备和场景彻底修复 |
| Home 预览与 RSS/邮件/设置 | 用户按清单手测；特别再次明确确认“RSS / 信息”按钮可正常进入。下方“RSS：…”仅缓存展示文字，没有点击事件，误点不构成入口缺陷 |
| 未配置邮箱页面 | 代码/27 项模拟测试通过；用户按清单报告未见异常。真实 Google/Microsoft OAuth 未配置 |
| 媒体 | 用户表示此前已测试成功，并明确要求不再追加测试。本轮 66 项 JVM 和静态回归通过，当前 APK 的 MP4/HLS 实机播放、保存、源站不可用复用未重新执行，不标为本轮端到端 PASS |

MIUI 拒绝 ADB `input` 注入（INJECT_EVENTS SecurityException），即使用户手动开启安全开关并重新授权仍拒绝，因而采用用户手测与只读日志核对，没有绕过系统策略。用户随后停止追加真机测试；测试资源服务器和本任务 reverse 收尾关闭，不删除应用数据。

本次限定回归以当前自动测试、Router/升级实测、RSS/Home 用户手测及用户此前媒体验收为依据。继续保留 P1 待验项：实际指定 App 失败无回退、RSS 文件夹/保存/正文及导入完整流程、第三方 Widget、媒体签名过期/HLS 请求头/物理断网、全部媒体实机复测、Profile 性能。真实 Gmail/Outlook OAuth 登录、撤销、服务端拒绝/过期响应及中文邮件实际发送未验证；模拟测试与未配置页面验证不能代替真实邮件投递。

## CI 与主线门槛

[PR #48 Run 40287476164](https://github.com/sunsimilarsun/OmniFlow/actions/runs/40287476164) 在 Runner 分配前失败，Android job `121454448725` 的步骤数为 0。GitHub annotation 明确为账户近期付款失败或需要提高支出限制；API 没有区分二者。需要账户所有者检查 Billing & plans。Profile 按设计跳过。

自动 Debug APK/SHA 上传与 **3 天保留期**已经保留，但本轮没有成功上传并核实存在的云端工件。不能把这个基础设施失败称为源代码编译失败，也不能虚构下载链接。

在上述限定回归范围内，未发现尚未解决的阻断性源码 P0。收口顺序为 PR #48 → #46 → #45 → main，使用正常合并且不绕过远端保护；实际状态以 PR 记录为准。云端账务阻塞和未覆盖端到端项目保留，不宣称全部功能验收完成。信息卡片 2.0 与真实 Codex 额度仍仅设计，后续按 PR-A 模型兼容 → PR-B 安全 HTTP/映射 → PR-C UI 推进；Codex 先做官方授权及额度可行性 Spike。
