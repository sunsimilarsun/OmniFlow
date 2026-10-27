# B10 文字摘录、时间点笔记与资料包 — 持续交接

更新时间：2026-10-27（+08:00）
状态：
- 已有源码：是；本任务分支已推送，main 尚未合并。
- 已接入真实入口：是；B05 内容库「我的摘录」、B05 内容详情「摘录原文选区」。
- 自动测试或编译通过：**否**；仅 20/20 项远端源码静态断言通过，不等于 Dart/Flutter/Room 编译。
- Android 实机验证：**否**。

## 基线与分支

- 当前已核对 main HEAD：`76fd7bce232cd368e1d223a244f20cdaa72783ac`。
- 本轮分支：`feature/r2-b10-excerpts-packs-20261027`，直接从该 main HEAD 建立。
- 本轮最近功能/测试代码提交：`667a44f94df0674ac43d5cabdc4818fae39b4cae`。
- 本轮独立 Draft PR：创建/更新后在 PR 描述与本对话报告，保持 Draft，不自动合并。
- 基线已包含 PR #71 的 R1 汇总；PR #75 (B05 Room v3 Inbox)、#76 (B09 详情动作)、#78 (B07 删除来源隐私) 均为并行 Draft，并不默认包含在本 PR 中。
- AGENTS.md 已核对：APK 交付需独立验证 Actions 工件上传，不能将本轮源码提交视为 APK。

## B10-A1：本轮实际提交的最小闭环

1. 在 `ContentDetailPage` 通过显式按钮打开原文选区页；只使用用户打开的 B05 已保存正文，readOnly TextField 保存 Flutter UTF-16 `TextSelection`，允许输入个人批注。
2. `ExcerptAnchor` 保存 `itemId/bodyHash/start/end/quote/before/after/unit=utf16`。对代理项进行 surrogate 边界校验、2048 UTF-16 单位选区限制、JSON canonical sourceKey 长度限制。Dart 所读的 `bodyHash` 必须来自 B05 的真实 `get`，不是客户端假算。
3. 复用 B05 **现有** `ContentClient.create` + `ContentWriteService`；一个事务写入 `kind=note`、`source_link.owner=b10_excerpt`、可解码但受限的 `sourceKey`、`sourceRevision=bodyHash` 与 `content_relation.excerpt_of`。没有新增 SQLite、SharedPreferences、文件副本、独立搜索索引、Room Entity/Dao 或迁移。
4. 保存前对原文再次 `get` 并核对哈希/精确 offset/前后文。B05 事务检查目标非删除状态，但 **未**在同一原子事务比较来源 bodyHash；因此极窄并发修改可能让新摘录一经保存即标记过期。绝不猜测重定位。
5. 原文哈希或精确位置不一致时，B10 引用严格过期；仅允许打开当前原文，不携带高亮锚点。B05 旧搜索命中的唯一文本重新定位逻辑保持不变，仅当 `requireExactHash=true` 时关闭该 fallback。
6. B10 独立列表通过 B05 原生 `list/search(kind=note, tag=b10_excerpt)` 分页与 FTS 检索；保留 building/degraded/partial 显示，不把暂时空结果冒充完整结果。详情通过 B05 `get` 读取笔记元数据和现存 `excerpt_of` 关系，核对最新来源后再回跳。
7. 同来源、版本、位置和原文的重复摘录会由 B05 `source_link` 唯一约束返回旧 itemId，不覆盖已有批注。删除 B05 来源会清除关系但不删除独立摘录内容及其来源元数据；B10 详情将关系缺失/原文不可用显示为无法验证并禁用定位。

## 实际文件及接口边界

- 新增 `lib/src/excerpts/excerpt_anchor.dart`：纯 Dart 锚点 DTO / B05 source_link 适配。
- 新增 `lib/src/excerpts/excerpts_page.dart`：原文选区、个人批注、摘录查询、详情与严格跳转。
- 修改 `lib/src/content/content_library_page.dart`：只添加入口及 `requireExactHash` 防猜测守卫。**这是其他 PR 共享接线文件**。
- 新增 `test/b10_excerpts_test.dart`：UTF-16 emoji/重复文本/分裂代理项/严格过期、列表筛选、来源回跳与 readOnly 选区实际 create 调用的 Flutter 单元/Widget 测试源码。
- 数据保存复用：`native/android/content/ContentRepository.kt` 的 `create/get/list/search`、已有 `content_relation` 外键与删源清边逻辑。
- 没有修改 `native/android/content/**`、Media3、B07 发送协议、Router/Home 首帧或外部 WebView 页面。

## 实际执行与未执行的验证

**已执行：**
- 通过 GitHub 读取最新 main、AGENTS.md、B05 代码与 docs、相关分支和 PR；核对 B05 Room v2 原生 `create` 同事务写 source_link 与 relation。
- GitHub 远端源码交叉结构断言：**20/20 PASS**（只证明已提交代码包含预期边界，非编译/逻辑执行）。
- 对已推送 Dart 源码和测试进行括号/字符串结构平衡静态检查：**4/4 BALANCED**；Flutter API 文档核查发现 `TextField.onSelectionChanged` 不存在，已改为控制器监听。
- GitHub compare `main...feature/r2-b10-excerpts-packs-20261027`：基线 `76fd7bce...`，8 个代码/测试提交，**仅 4 个文件**有变化、ahead 8 / behind 0。

**未执行，不宣称通过：**
- 没有本仓库完整本地 checkout（容器无法解析 github.com 私有仓库）；本环境无 `dart`、`flutter`、Android SDK。
- `flutter analyze` / `flutter test test/b10_excerpts_test.dart` / `flutter test test/content_library_ui_test.dart`：未执行。
- Android Host bootstrap、Room 编译/迁移、`./gradlew :app:testDebugUnitTest`、APK build、`adb install -r` 覆盖安装及真机交互：未执行。
- 20/20 是静态断言；不能替代 Flutter Widget、B05 实际 SQLite、Android 真机读写成功证据。
- 本 PR 无 APK 工件；如 GitHub Actions 在 runner 的任何 step 前失败，应标记环境阻塞而非源码编译失败。

## 风险、冲突、待集成清单

1. **共享文件冲突**：`lib/src/content/content_library_page.dart` 与 PR #75、#76、#78 有重叠。总控按最新 B05/B07/B09 结果串行移植本 PR 小范围入口与 `requireExactHash` 守卫；不可用整文件覆盖新功能。
2. **列表索引弱点**：当前 B10 分类依赖可被 B05 普通笔记编辑器移除的 `b10_excerpt` 标签。若移除，笔记仍在 B05 但不出现在专用摘录页。后续由 B05 owner 提供原生 `sourceOwner` 条件查询或稳定不可编辑 subtype，再从标签过滤迁移。禁止 B10 自行并行写 Room migration。
3. **并发边界**：保存前复核和 native 关联目标存在性并非单事务来源 hash CAS。若源正文恰好同时变化，只保留过期引用，不执行可疑位置回跳；B05 后续可提供 sourceBodyHash CAS 接口。
4. **删除语义**：删除源只清边不级联删除引用笔记，引用笔记保存的选区文本仍在内容库。若将来要求“删除源同时删除全部派生摘录”，必须另行设计有确认和可恢复幂等收据的 B05 事务，不应悄悄丢用户笔记。
5. **部署/行为风险**：Flutter Selection 交互、列表对长篇正文的布局、FTS 中文检索、Reader 摘录正文范围、Android 旧数据升级均待实际验证。当前 B10 只支持已有 B05 文字正文，不支持网页原 DOM 高亮、PDF 原件、媒体笔记和资料包。
6. **媒体依赖**：PR #77 MEDIA-A3 的 `seekToSnapshot`/稳定 media epoch 尚未合入 main，B10-A2 不能使用旧无防护 seek 接口。

## 下一轮第一步

在具备 Flutter、JDK 与 Android SDK 的独立 worktree 检出本 PR HEAD：

```sh
flutter analyze --no-fatal-infos
flutter test test/b10_excerpts_test.dart
flutter test test/content_library_ui_test.dart
python3 tools/run_content_contract_smoke.py
python3 -m unittest discover -s tools -p 'test_content_*.py' -v
```

根据真实编译与测试输出修正首个失败，随后由 B05 负责人确认未来 sourceOwner 过滤契约；在 Room schema owner 串行协调与真实 Android 设备验证后，再推进 B10-A2 媒体时间点笔记。**本次交接提交最终 SHA 只在 PR 与回复记录，不在此文档自引用。**
