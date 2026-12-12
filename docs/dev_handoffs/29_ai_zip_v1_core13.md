# AI ZIP v1 / Core13 模块交接（2026-10-29）

固定基线：8a1781ce74066f1f2d061462d41196d21b39eaa6  
分支：feature/ai-zip-v1-20261029  
详细说明：docs/AI_ZIP_V1_20261029.md

## 本轮提交

- 模块私有原生运行时：AiZipEntry、AiZipScreen、AiZipHistory、AiZipTransport；AI 模块单独拥有 ZIP 的 encrypted schemaVersion=3 历史，原 Flutter 数据不会自动迁移。
- Core13 固定 class、chat/history/settings 三路由；沿用 RouterAiDraftPortAdapter 和 RouterAiDraftStore，新增当前进程一次性 second-hop 许可。
- HTTPS-only Chat Completions SSE、流式中断、requestId/attemptId 持久预留、防重放、确认重试、上下文限额、消息删除和全量隐私清理。
- AndroidKeyStore AES-GCM 来源隔离凭据，不写入普通备份；必要的 native/JVM/静态测试源码、独立 ZIP 打包、同 Core13 APK 签名及 DEX 兼容校验脚本。
- docs/AI_ZIP_V1_20261029.md 给出 Windows 命令、风险、限制、完整验收矩阵。

## 未完成与约束

此执行环境没有 Flutter/Android SDK、Core13 已签名 APK、签名私钥或 Android 真机；未实际运行 Gradle/Flutter/Android 单测，未编译、签名或安装 ZIP，未使用真实 API Key 联网。不能宣称通过。用户明确要求 GitHub Actions 每次经同意；本分支没有触发 Actions，也没有合并 main。

Core13 缺少 Notes 用户授权读取和 Actions 类型化建议提交接口；只能打开已安装 Notes 或 Actions 对应页面，不能共享私有内容或执行任何动作。这两项接口由 M00 独立确定，不能由 AI 私自修改 Core13 ABI。

## 集成与验收顺序

1. Windows 本地仓库切本分支，执行 Python guard / AI staging preflight。
2. 使用 Core13 实际 ARM64 Release APK 和相同签名证书，执行 scripts/build_ai_zip_release.ps1 -RunTests；处理任何真实 Gradle/Robolectric 错误。
3. 检查 verify_ai_zip_pair.py、verify_zip_binary_compatibility.py 真实报告、ZIP SHA256。
4. Android 设备依次验证 ZIP 安装/更新/停用/回滚、Router 一次性授权/进程死亡、真实 HTTPS SSE/停止/错误/手动重试、历史/引用/凭据清理、模块缺失。
5. 等待 M00 正式决定 Notes/Actions 类型化出口，不抢改 Core 公共代码。
