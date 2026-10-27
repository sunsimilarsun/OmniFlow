# R3 全分支汇合与 Windows 本地 APK 构建

日期：2026-10-27；目标：`integration/r3-functional-candidate-20261027`。

用户本轮明确要求核对所有分支、补齐合并后本地编译 APK。本轮不运行 GitHub Actions，不发布 Release，不合并 main，不删除来源分支。

## 合并核对

- 拉取最新远端后，候选基线 `2d9016d` 已包含 17 个 R2/R3 功能分支、两个 R2 集成分支和 main `3d148fa`。
- 唯一未纳入的是 `integration/replan-r1-20261027`（`cb9f0c0`），有 18 个独有提交；检查发现其中的系统 Sharesheet 文字/链接保存入口仍未进入候选。
- 合并提交 `d4543e0b4fce922ee43cb48aa482c6052c7e7617` 保留双方祖先关系，纳入 `ContentShareActivity`、分享输入校验、幂等回执、两平台 Host 接线及用例。
- 冲突处理保留 R3 FTS4 搜索、归档、Markdown、收件箱、待办、Documents SAF、Home 和 AI 功能；旧 `list(textQuery:)` 作为显式兼容入口保留。内容库搜索界面继续使用 FTS，不退回正文全表扫描。
- `git for-each-ref --no-merged=HEAD refs/remotes/origin` 无输出，说明核对时所有远端分支均为最终候选的祖先。没有把祖先检查当成功能验收。
- 在独立 worktree 操作，原始主目录和嵌套克隆的未提交文件保持原状。

## 本地构建与产物

- Flutter 3.35.7、Dart 3.9.2、JDK 17.0.20.1、Android SDK 36。
- `scripts/bootstrap.ps1` 成功；实际解析并锁定 `flutter_markdown_plus 1.0.12` 和 `markdown 7.3.1`。
- Room/KAPT 实际生成 schema `3.json`，未手写 schema identity hash；历史 `2.json` 保留。
- `flutter build apk --debug --no-pub` 成功，首次 Gradle assembleDebug 用时 298.5 秒。
- 包名 `dev.omniflow.omniflow`，版本 `0.3.0+9`，minSdk 24、targetSdk 36；APK v2 签名验证通过。
- 完成两处无效 Dart 类型断言清理；修正内容详情测试的异步偏好存储 fixture 和 Markdown 编辑测试视口，不削减原断言。
- APK、SHA-256、完整提交 SHA 和日志放在 `D:/Android/Builds/OmniFlow-r3-20261027/`；以该目录的 `build-info.json` 对应最终产物。

## 验证边界

- `dart analyze`：0 error、0 warning、23 info。
- Flutter 定向回归：41 项通过，覆盖 ContentClient、内容库详情、全文结果导航、Notes/Markdown、Documents、Home 焦点投影、Workspace launch。
- Python：分享 Host 3 项、Documents Host 4 项通过；Content Host 同步 40 项中 36 通过、4 个平台相关跳过。Host 源码同步检查、Room patch 检查和分享 Manifest 二次应用均通过。
- Android/JUnit 定向验证结果见同目录 `android-focused-tests.log` 和构建证据；本记录不将 APK 编译成功等同于全部测试通过。
- 未运行全仓测试、手机安装、旧数据覆盖升级、真实权限/通知、中文 IME、后台播放或真实网络/API 验收。保留 PR #91 Draft 状态。

原候选文档和交接文件中的“未构建”描述属于之前轮次；本文件记录此次实际本地执行的补充证据。
