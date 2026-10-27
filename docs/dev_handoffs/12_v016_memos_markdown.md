# OmniFlow v0.16 备忘录纯文本／Markdown 交接

更新：2026-10-27；模块负责人边界：B05 内容笔记格式与备忘录界面，不负责提醒调度或外部目录权限。

## 基线与范围

- 起点：R2 集成候选 `integration/r2-functional-acceptance-20261027` 的 `220ce70d75e784f5b79a9e32aeacfa6168f3686c`。
- 独立功能分支：`feature/r3-v016-memo-markdown-20261027`，首切片源码提交：`460a025cabbd34d5e85abe2a90149f6cf8c151e3`。
- 原 B05 Room `content_item.body_format` 已存在，但 Repository 严格只接受 `plain`；本切片让 `note` 额外支持 `markdown`，其他内容类型仍只能 plain。数据库**没有提升 schema version**。
- v0.16 UI Demo 的备忘录是使用浏览器 localStorage 的纯文本交互原型，不提供真实 Android 通知、可直接编辑的 `.md` 文件，不能以 Demo 视图作为验收证据。

## 本轮实际写入 GitHub 的代码（未编译测试）

1. `ContentContract` 的 `ContentDraft/ValidatedContent` 增加默认 `plain` 的 `bodyFormat`；只允许 `plain` 或 user-authored `note + markdown`。
2. `ContentRepository` 原生 create/read/update/detail 传递实际 `bodyFormat`，维持现有 body SHA、revision CAS、事务性收据；`ContentDao.replaceContent` 在相同事务更新已有列 `body_format`。
3. `ContentClient.ContentEntry.bodyFormat` 兼容旧返回，缺省 `plain`。
4. `ContentEditorPage` 在笔记模式显示“纯文本/Markdown”选择；Markdown 可编辑源码并人工打开局部预览。内容详情另外提供按需 Markdown 预览页，不替换 B10 源码选区或 B05 锚点。
5. 依赖 `flutter_markdown_plus ^1.0.12` 的 `MarkdownBody` 作为格式化预览。预览不自动加载网络图片或打开链接，避免未经用户确认的网络请求。
6. 新增 `lib/src/content/markdown_preview_page.dart`；`pubspec.yaml` 加依赖，**尚未运行 `flutter pub get`，`pubspec.lock` 尚未随之更新**（用户要求所有功能完成后再统一安装依赖和测试）。

## 尚未实现的完整需求

- `Documents/OmniFlow/Notes/*.md` / `.txt` 的实际文件读写、SAF 授权、改位置、持久 Uri、同步冲突、重新授权；属于独立 **R3 Storage** 工程，不能将当前 B05 格式支持冒充公共文件导出已完成。
- 备忘录专用列表/置顶/归档/分类/独立版本历史、草稿自动保存、Markdown 工具栏、外部文件导入与双向改动协调；属于后续 **R3 Notes** 切片。
- 真正待办清单/提醒闹铃、通知与重启重建；属于 **R3 Tasks/Reminders**，复用笔记 ContentRef。
- 该功能沿用 R2 候选 Room v3，需等其实际生成 `3.json`、通过升级/编译；本切片不试图升级或清库。

## 执行与验证分级

- **代码已提交**：8 个文件修改／新增，PR 待创建/更新；是源码候选。
- **测试实际执行**：无。本轮用户明确要求先完成功能再一次性测试，因此未运行 Flutter analyze/test、Gradle/Room/Android 构建、真机、Markdown 渲染或旧数据升级。不能标记任何自动测试“通过”。
- 开始全量验收前，应检查 `flutter_markdown_plus` 实际 pub 解析、generated lockfile、Markdown 正文保存与重启读取、已有 plain note 无损迁移、B10 引用锚点、旧 B05 ContentBridge 兼容、Markdown 网络媒体禁止自动访问。
- 如果此切片实际功能发生编译错误，优先修根因，不删除老测试或增加 destructive migration。

## 下一轮第一步

在同一功能分支继续完成“备忘录列表/置顶/归档/分类/格式切换及文件导出接线”；先与 R3 Storage 明确 Documents tree URI 和版本冲突协议。所有源码与交接文档分开提交并推送，保持 Draft，直到用户安排统一验收。
