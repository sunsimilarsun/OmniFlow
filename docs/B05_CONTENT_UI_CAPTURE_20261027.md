# B05 内容库 UI 与显式采集 — 开发候选（2026-10-27）

> 此文档记录**已提交的源码路径**，不是 Android 真机验收报告。依赖 Draft PR #60，基线来自 `integration/b05-b08-audio-20261027`。本候选不替换旧 RSS 订阅/已读/缓存，不接入 Router 首帧。

## 可操作的入口（以编译成功、设备验证为前提）

1. Flutter 工作区「OmniFlow 设置」→「我的内容库」→「新建」→ 选择笔记或网页链接 → 输入标题、正文（笔记）和标签 → 明确点击「保存到内容库」。只在 native `ContentBridge.create` 提交事务并收到成功回执后提示成功。
2. 内容列表：全部、稍后阅读（`readAt == null`）、收藏、笔记、精确标签筛选；标题搜索明确只按标题。原生 cursor 分页，每页最多 30 条，不加载正文。具备空结果、加载、失败重试和已到末页提示。
3. 内容详情：正文、来源 URL、来源说明、标签、bodyState/coverage、revision；独立切换收藏/已读；编辑笔记正文、标题和标签；删除前二次确认。编辑走 `expectedRevision`，冲突保留本地草稿，不自动覆盖版本较新的记录。
4. RSS 卡片：文章右侧「保存到内容库」按钮→仅链接预览→明确保存；现有 `HotItem` 缓存只有标题、URL、发表时间，无可靠文章正文，因此保存为 `kind=rss, bodyState=link_only, bodyCoverage=none`。来源键是 RSS feed URL 的 UTF-8 长度前缀加文章 URL，同一订阅同一文章重复写回原 itemId，不覆盖用户编辑内容。**不会修改 RSS 已读或订阅状态**。
5. Android 浏览器：右上角净化菜单→「保存网页到内容库」，复用现有 `BrowserContentScripts.extractReaderText`；预览标题、来源及 Reader 文本，选择保存正文摘录或仅链接；Reader 失败只能保存链接。校验同一标签/WebView、导航 generation 和 URL。成功路径写入 `ContentRepository.execute(create, ...)`，与 Flutter ContentBridge 使用同一 Room 事务仓库。截断文本不冒充来源全文：`extracted/excerpt`。

## 技术边界

- 内容写入的 SQLite/Room 数据库、幂等回执和 CAS 版本均来自依赖 PR #60，当前提交**未调整 Room v1 schema**，也未另建 SQLite、SharedPreferences 内容库或生产内存数据库。
- Flutter `ContentWriteService` 对超时、协议失配或 Bridge detach 先查同键 `receipt`，未查到才原参数原键重试一次；仍不确定则保留草稿/键并明确提示，不宣称保存成功。
- 浏览器保存使用惰性专用后台线程，不调用路由 last-wins mailbox，不通过 navigation intent 传正文。Activity 关闭后不取消正在执行的保存；进程杀死时仍可能无法拿到 UI 回执，重新采集同一 URL 将定位原来源条目。
- 手动输入/粘贴：通过文本框用户主动输入，**不**读取系统剪贴板、不扫描其他应用。Android 系统分享接收器、外部 MIME/URI 采集目前**未开发**，不宣称支持永久附件 URI。
- 实际 Room FTS 查询、索引状态/重建、中文 phrase 复核、查询预算 partial 和 Router 内容搜索 Provider **未实现**；标题搜索是唯一已接入的搜索类型。没有 Dart 全库正文扫描。
- 未实现旧收藏迁移、附件/云同步/备份、AI 自动摘要、B09 Action Engine。

## 验证与集成门槛

优先执行：

```sh
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
python3 tools/run_content_contract_smoke.py
bash scripts/bootstrap.sh
python3 scripts/sync_content_sources.py --project . --check
python3 scripts/patch_content_room_host.py android --check
flutter analyze --no-fatal-infos
flutter test test/content_client_test.dart
flutter test test/content_write_test.dart
flutter test test/content_capture_identity_test.dart
flutter test test/content_library_ui_test.dart
(cd android && ./gradlew :app:testDebugUnitTest --no-daemon)
flutter build apk --debug
```

设备同签名 `adb install -r` 覆盖安装（禁止清数据）后依次做：

- 真实笔记→写入→列表分页→详情→编辑→关闭 App→重新打开，标题/正文/标签/收藏/已读仍存在。
- 与其他实例并发编辑触发 `REVISION_CONFLICT`，草稿不丢失；断开/丢弃回复查询原 `receipt`，同来源重复保存不覆盖编辑正文。
- Reader 成功存 excerpt、失败存 link_only；在 JS 回调前导航/切标签，必须拒绝过期页面结果。
- RSS 重复采集和跨 feed 相同 URL 均按设计复用或区分；保存和删除不改变订阅与 RSS readKey。
- 原浏览器脚本/Adblock、AI 安全存储、音频播放和媒体缓存作受影响入口回归。

本对话工具执行环境缺少 Flutter、Dart 与 Android SDK，不能据静态代码自称以上测试已通过；GitHub Actions 若在任何 step 开始前就失败，则是 CI 环境阻塞，不等于测试源码失败。
