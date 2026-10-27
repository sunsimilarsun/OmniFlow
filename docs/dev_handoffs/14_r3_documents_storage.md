# R3 Documents Storage：用户可访问文件目录（首切片）

更新：2026-10-27（UTC+08:00）
仓库：sunsimilarsun/OmniFlow
模块专属分支：feature/r3-documents-storage-20261027
独立 Draft PR：https://github.com/sunsimilarsun/OmniFlow/pull/87
功能代码最新提交：2734cbe520caa1f1797f2c01bb2674d2231749e0
状态：**代码已提交与推送；测试、编译及真机均未执行，功能未经验收。**

## 1. 实际源码基线

- main：3d148fadb9180a22b9fbe38c5f5661cfd6a789e9。
- R2 总验收候选：PR #83，integration/r2-functional-acceptance-20261027，220ce70d75e784f5b79a9e32aeacfa6168f3686c；未合并、未完整验收。
- R3 Markdown 格式：PR #84，feature/r3-v016-memo-markdown-20261027，e007a981efe008876acf2cbbc56c72189933d5ce；当前 Documents 任务从此准确 SHA 新建独立分支，不重复修改 B05 body_format/schema。
- 已发现并行 PR #86（feature/r3-v016-notes-list-archive-20261027），也修改 lib/src/content/content_library_page.dart 与 native/android/content/ContentBridge.kt；后续须审查双向增量并合并，不能用整文件互相覆盖。
- AGENTS.md 要求有 APK 编译交付时提供实际 Actions 构建工件。本轮附件明确先做功能、最后统一测试，因此没有构建/交付 APK。

## 2. 本轮已写入并可查的代码

### Android SAF 用户目录

- native/android/content/DocumentsWorkspace.kt：基于系统 DocumentsContract 与用户授权的 tree URI；从不把 Documents 绝对路径当成可写目标，不要求 MANAGE_EXTERNAL_STORAGE；首次创建或复用 OmniFlow/Notes、Tasks、Exports、Attachments、Backups。
- 只读状态接口区分 unconfigured、available、read_only、permission_revoked、workspace_missing、provider_unavailable；检测持久 read/write URI grant，保存 treeUri/workspaceId。
- 对 DocumentsProvider 的子目录枚举设置最多 2000 条上限，对单篇笔记 UTF-8 读写上限 2 MiB。文件名由经过 UUID 规范化的 itemId 和固定扩展名生成，禁止用户输入任意目录路径； provider 改写文件名时明确拒绝。写后重新读取并验证 SHA-256。
- 记录最小文件投影到 App 私有 SharedPreferences（documentId、格式、哈希、Room revision、授权树），**不是第二套笔记数据库**。写入失败保留 pending:itemId 标记，数据库数据不删除。
- 已有同名文件、被移动/删除文件、被外部更改哈希、版本回退、格式改变（.txt/.md）默认拒绝覆盖。显式 publishCopy 可以生成不同文件名副本，但不替换原始文件绑定。
- native/android/content/DocumentsPickerActivity.kt：只接收系统 ACTION_OPEN_DOCUMENT_TREE 的真实授权；Documents 是 EXTRA_INITIAL_URI 的建议而非硬编码目标。对选择取消或异常不删除旧目录。已有文件投影时更换树会拒绝并要求先迁移。
- native/android/content/DocumentsWorkspaceBridge.kt：Flutter 通道 dev.omniflow/documents.v1；方法 status、chooseTree、publishNote、inspectNote、publishCopy；操作在专用有界 worker 上执行，Flutter 工作区释放后关闭，Router/Home 首帧不执行 SAF 或 Room。

### 用户流程和 Host

- lib/src/content/documents_workspace_client.dart：与原生桥接同名方法，保留原生错误码。
- lib/src/content/documents_workspace_page.dart：内容库「用户文件」入口，状态/目录授权、Room note 列表、手动保存 .md/.txt、冲突正文预览、由用户选择不动作/将外部内容作为**新**笔记导入 B05/将数据库版另存副本。
- lib/src/content/content_library_page.dart：仅新增导出入口；既有 B05 内容列表、搜索、B09 动作、B10 摘录不替换。
- native/android/content/ContentBridge.kt：只在显式 Flutter workspace 构造 DocumentsWorkspaceBridge，并在关闭时释放；没有改 native/android/MainActivity.kt。
- scripts/patch_documents_host.py：注册 non-exported .content.DocumentsPickerActivity，无额外储存权限；检测重复/不安全声明并拒绝覆盖；默认只读，--apply 才更改 Host。
- scripts/bootstrap.sh 与 scripts/bootstrap.ps1 均对生成的 Host 应用同一 patch_documents_host.py；现有 scripts/sync_content_sources.py 会自动同步 native/android/content/*.kt，不需重复复制新实现。
- 没有修改 B05 Room schema、主数据库、MainActivity、路由快捷入口、凭据储存、脚本执行开关或邮箱功能。

## 3. 本轮已提交 SHA（GitHub 持久存在）

1. 1239349f2d1a738fa2d379fb785001ddd246de33：原生 SAF 服务、权限 Activity、通道。
2. da718ec556e100392779dd42d442c6e6130be020：Flutter 文件页面/客户端和 Host manifest patcher。
3. 64b702ac39c7924a3d24cd45fe0fd03c11c91b66：B05 内容库入口、原生 bridge 与双平台 Host 接线。
4. bfec9d16fcf59f285fafa73e380873e54ca89651：延后执行的 Flutter/Python 回归用例，拒绝 provider 自动改名。
5. 2734cbe520caa1f1797f2c01bb2674d2231749e0：限制冲突预览弹窗的高度。
6. 本 handoff 另行提交；最终文档提交 SHA 以 PR HEAD / 本轮报告为准，不自引用。

## 4. 未执行的测试（全部是待验收，不是 PASS）

根据附件要求，本轮**未运行**：flutter pub get、Flutter analyze/test、Kotlin/JVM/JUnit、Python unittest、Gradle/Room、Android APK 构建、系统文件选择器、设备调试、实际文件写入或同签名覆盖升级。

已新增但未运行：
- test/documents_workspace_client_test.dart：MethodChannel 协议、参数原样传输、外部冲突返回、不把失败作为成功。
- tools/test_patch_documents_host.py：Manifest 仅注册一次、幂等、拒绝 exported/重复 Activity、不加入全盘权限。

集中测试时建议覆盖：Android 10/11/13/15 不同系统 DocumentsProvider；选 Documents 或自建 OmniFlow 文件夹；读写授权撤销；只读云端 provider；创建 .md/.txt 后重启确认；相同 revision 重试、文件被重命名/删除、provider 改写文件名、外部改文冲突与显式副本；2 MiB 边界、Unicode、目录中文名、取消 picker；B05 Room 旧数据及 R2 v2→v3 迁移；Windows/Bash Host patch 幂等；R2 功能全仓回归。

## 5. 已知未完成与工程风险

- **本轮只实现首次授权及手动笔记文件导出**：尚无新增/编辑 B05 笔记自动镜像、后台定期协调、最终同步重试中心与迁移队列。因此内容库新保存只保证 Room，不能宣称同步到 Documents。用户必须进入「用户文件」并点击「保存文件」。
- 当前已提供显式另存副本和冲突预览，但对外部文件失联尚未提供浏览选择/重新关联流程；改变已有文档格式需要另存，尚无完整双向转换与升级同步协议。
- 更换存储位置时如已有导出，先拒绝切换以保护旧文件。尚需实现迁移/复制进度、取消、崩溃恢复、校验后切换；不能静默覆盖旧位置。
- Tasks 的用户可读 JSON/Markdown 输出、Exports/Backups/Attachments 文件调用方接线尚未实现。这些目录只建立，不储存 API Key、Cookie、审核批准或自动运行开关。
- SAF 多提供方的 write/truncate 与 display name 行为差异未验收。**哈希检查与文件写入之间存在跨进程竞态**；Android DocumentsProvider 无跨应用可移植的 CAS API，此版本只是 best-effort 预检 + 后检，不能保证并发编辑绝对无覆盖。后续应设计非覆盖版本文件/明确人工合并策略。
- 生成的 Android Host 未实际运行 sync/manifest 补丁；不能声称编译、文件写入或权限流程已通过。

## 6. 下一轮第一步

由 R3 Storage 开发对话基于最新 PR #87：
1. 核对 #83/#84/#86 HEAD、同范围 PR 和本 handoff，保留全部现有成果与分支。
2. 优先设计与接入 Room note 成功写入后的持久 **pending → 同步 → 冲突** 队列，不新增另一套 memo DB；首要解决外部文件并发编辑安全和损坏文件恢复，再实现失联重定位。
3. 在存储权限/迁移模块实现用户显式迁移，列出计划、进度、取消和恢复策略；不要用重命名充当 Markdown 与 TXT 转换。
4. 由 00 总控在用户安排的统一验收阶段执行真正的工具链与实机测试；各功能并行时不要自行重跑。

单独集成冲突提醒：PR #86 也更新 ContentBridge.kt/content_library_page.dart；保留 PR #86 备忘录入口、归档/工具栏与本 PR SAF 文件入口，逐行三方合并。
