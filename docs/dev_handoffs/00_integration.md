# OmniFlow R2 集成总控接续记录

更新时间：2026-10-27 13:16（UTC+08:00）
仓库：sunsimilarsun/OmniFlow
本轮采用 main HEAD：76fd7bce232cd368e1d223a244f20cdaa72783ac
独立开发分支：integration/r2-acceptance-20261027
Draft PR：https://github.com/sunsimilarsun/OmniFlow/pull/73

## 状态（不得混为一谈）

- 已有源码：main 已包含 #71 集成的 B05/B06/B07/B08/B09/MEDIA 功能；随后 76fd7bc 进行了本地编译修复。
- 本轮真实接线：新增只读的 R2 CI 构建证据校验命令，没有修改 Android 运行时/用户数据。
- 本轮自动测试：新增逻辑 11 项在当前隔离 Python 工作目录执行并通过；非全仓通过。
- Android 实机：未执行；Room v1→v2、旧数据同签名覆盖升级未验证；不可称为正式 APK 发布。

## 本轮已推送的功能代码及测试提交

1. db98f65abd18757d597c41841846d0cc32b48de3：新增 tools/r2_ci_evidence.py 与 tools/test_r2_ci_evidence.py。
2. 7fdd76a27caa16ac7a3ad8d1aad966468ffcceea：支持 PowerShell 5.1 UTF-16、UTF-8 BOM JSON 导出并增补回归测试。
3. 本交接文件与 INDEX 在功能代码提交之后单独提交；最终文档 HEAD SHA 在 PR 和本轮回复中记录，不在此自引用。

所改生产业务文件：无。数据库/schema、Manifest、Flutter、Native Host、本地配置：无修改。
新增工具不联网，不请求 GitHub 权限，不触发构建；它仅审计开发者已导出的 Actions JSON。

## 运行方式与证据定义

在拥有 GitHub CLI 登录权限的开发机器上获取同一 run 的 JSON：

    gh api repos/sunsimilarsun/OmniFlow/actions/runs/RUN_ID/jobs > jobs.json
    gh api repos/sunsimilarsun/OmniFlow/actions/runs/RUN_ID/artifacts > artifacts.json
    python3 tools/r2_ci_evidence.py --jobs jobs.json --artifacts artifacts.json --expected-sha FULL_COMMIT_SHA

脚本接受 UTF-8 / UTF-8 BOM / UTF-16 BOM。完成并核对同一 run、commit、未过期且非空工件及 Build/Upload 成功步骤后，退出码 0；证据不足为 1；无效输入为 2。此结果只证明 CI 上传工件的指定证据，不证明实际 APK 安装、Room 迁移或运行时行为。

## 实际检查与测试结果

- 从 GitHub 核对 main、AGENTS.md、android-apk.yml、bootstrap.sh/.ps1、#71、历史构建报告、源 PR 和最新分支/PR。此前没有 docs/dev_handoffs 目录，也没有本任务开放的 Draft PR。
- main 76fd7bc 的 docs/LOCAL_BUILD_20261027.md 记录 Windows Flutter 3.35.7/Dart 3.9.2、JDK 17 与 SDK 上的 Debug APK 构建成功；这是以前会话的仓库记录，不冒充本轮重跑。
- GitHub Actions main run 40449698669（0503cb19）android job 122009267601：已完成失败；单独查询 job steps 得到 []。可断定无已执行步骤的证据，无法仅据此确定 Runner、账务或工作流策略中的哪一项导致。
- 本 Draft PR #73 当前 HEAD 6611f49e 的 Actions run 40454137031：https://github.com/sunsimilarsun/OmniFlow/actions/runs/40454137031；android job 122023404505 为 failure，查询 steps 得到 []；读取 job logs 返回 BlobNotFound/404。此记录不是 Flutter/Gradle 编译结果，具体 Runner/配额/策略根因仍未知。
- 本轮当前容器：Python 3.13.5 / Java 21，有 bash；没有 flutter、Gradle/Android SDK 或 Windows PowerShell。本地 git ls-remote 因 github.com 无法解析而失败，因此不能克隆全仓或运行它的真实全量测试。
- 在隔离工作目录运行 python3 -m unittest discover -s tools -p 'test_r2_ci_evidence.py' -v：11 项通过，0 失败；python3 -m py_compile tools/r2_ci_evidence.py tools/test_r2_ci_evidence.py：通过。
- 上述测试是与已推送工具源码内容一致的本地独立拷贝测试；不是完整工作树测试，也不等于 GitHub Actions 通过。

## 未执行与遗留风险

- 本轮未运行 python3 -m unittest discover -s tools -p 'test_*.py'（全仓不可用）；亦未运行 flutter analyze --no-fatal-infos、flutter test、Windows/Bash 完整 bootstrap、cd android && ./gradlew :app:testDebugUnitTest --no-daemon、flutter build apk --debug。
- 此前 Windows 构建记录显示 Python 337 项中 6 失败、8 平台跳过；Room host patch 定向重测仍有 2 失败。Flutter 初跑有 14 失败，AI UI 等待未完成而中止。不是本轮测试数，不标绿。
- PR #73 已重现 Android job 无步骤、无可读 job log 的 CI 执行前阻塞；需从 GitHub 仓库 Actions 页面/账务/Runner 权限检查实际提示。不以脚本输出冒充正式下载链接。
- 旧版内容保存/FTS、B07 外发、B08 脚本回退、B09 Intent 确认、B06 Home 快照、Media3 后台/锁屏、旧数据保留均尚待设备级覆盖测试。

## 共享文件及冲突

本轮没有修改 lib/main.dart、native/android/MainActivity.kt、native/android/BrowserActivity.kt、Room schema、AndroidManifest、scripts/bootstrap.* 或 workflow。INDEX 仅由总控维护；后续其他模块的新增 Draft PR 须即时更新 INDEX 并核对共享入口接线。

## 下一轮第一步

在现有 Windows Flutter/SDK 环境的独立 worktree 检查 76fd7bc 及此 PR 依赖后，先运行：

    python -m unittest discover -s tools -p 'test_content_room_host.py' -v

同时检查 PR #73 run 40454137031 的 Runner/账务/仓库策略提示，并定位当前剩余两项 Room Host 补丁测试失败的具体断言/traceback，再在必要的脚本与测试中修根因并定向复测；随后运行完整 scripts/verify_p0_local.ps1 与 Android/Flutter 套件。所有结果必须真实记录，不能为消除失败而删除测试、重建用户数据库或覆盖并行分支。
