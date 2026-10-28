# B10 首批功能切片交接 · 2026-10-28

输入基线为 B10 `7018c90c62d3969cb0026c6b5e35f27f68308afc`，规划提交为 `cf03a51cd2f84b199be5feb272cf7366327fda73`。候选分支 `codex/b10-first-functional-slices-20261028`。本记录只覆盖 I1a、I2a 与 D1a 候选，后续工作仍由 [ROADMAP.md](ROADMAP.md) 统一安排；不表示整工程功能或迁移已完成。

## 实际交付

### I1a：聊天可靠保存与入口凭据

- Router 冷/热入口、普通 AI 命名路由和设置入口复用 `SecureAiCredentialAdapter`。请求外发前重新读取当前来源的安全凭据；换 Key、移除 Key、读取失败不沿用旧页面缓存发送。
- 原 `omniflow.ai.chat.history.v1` preference key 保存 schema v2，兼容读取 v1；没有第二套历史库。生产 controller 使用同 isolate 单写者读改写当前历史，更新对应实体，不覆盖另一个页面刚保存的会话/设置。
- `send(text, requestId: ...)` 返回可查询 `AiMessageReceipt`：固定 requestId、conversationId、userMessageId，以及显式 attempt 列表。用户消息、未知发送预留和回复占位在同一次历史提交中写入，回读确认后才能开始 API 请求。
- 预留失败不外发；写成功但 ACK 丢失时保留原文和请求 ID，重查已保存映射，不重复发送。最终回执保存失败保留未知状态；显式重试追加 attempt，不增加用户消息。
- 输入框仅在查到持久回执后清理，期间用户新输入不会被旧请求清空。完成回调按当前历史/消息/attempt 核验，删除会话和隐私清理后不复活旧内容。
- 安全凭据与历史是两个提交边界：凭据成功而模型设置保存失败时报告部分提交，不伪造整体回滚。

限制：同 requestId 去重只覆盖保留中的历史。整会话删除/隐私清理会删除映射；缺回执不代表从未发送。I1b 自动尝试前必须完成退休请求保护、持久草稿与进程恢复。当前 Router 仍预填、由用户发送；没有远端 exactly-once 或跨进程 CAS 保证。

### I2a：真实 Home 摘要与精确打开

- TodoStore 成功提交后发布今日及逾期数量、最多3个标题和原ID；下一提醒来自当前 revision 匹配、未完成且已登记的未来调度，反映 fired、snooze 和停用。
- ContentRepository 提交后发布最多12个收藏且未归档/删除的 NOTE 标题/原ID，包含符合条件的摘录 NOTE，不复制正文。打开现有 Notes 列表可补建旧收藏摘要。
- Todo/Memo 使用独立更新时间；v2 记录本地日期和时区，旧 Flutter v1 发布不能擦除 native ID 或替其他片续期。返回 Home 重新评估过期状态和通知权限，即使缓存文本没有变化也重绘。
- 卡片正文点击在 worker 复核真实实体后按原ID打开；布局操作移到长按。待办ID进入统一导航信封，冷/热启动不依赖另一份可变目标。旧任务、删除/归档/取消收藏实体不会按同标题或重复任务的新ID替代。
- 派生快照写失败不回滚已提交业务，不把成功保存报成失败。Home 首帧仍只读轻量缓存；没有新增启动期 Room/SQLite/SAF 扫描。

限制：I2b 的持久失效队列、写后崩溃/发布失败补偿和静置前台跨时间边界主动刷新未完成。当前写后发布和显式业务页重建，不保证崩溃窗口中的旧摘要立即消失。真实 Alarm/权限/Widget/ROM 行为仍需设备验收。

### D1a：文件组候选协议与纯预检

新增 `WorkspaceGroupProtocol`、`WorkspaceGroupPolicy`，以及 [S00 vNext 候选规范](storage/S00_WORKSPACE_PORT_V1.md)。普通 NOTE 的 Markdown 和原元数据双成员绑定长度/hash、父提交、格式/owner版本；区分 row revision、完整源指纹/图水位与文件 generation。

测试覆盖缺成员/错误hash/格式、父版本和分叉、相同行revision下入向关系改变、重复owner/source身份、绑定错误的恢复证明、外部编辑原始字节保留及幂等候选。

所有预检结果始终 `canPublish=false`、`authorityActivated=false`；一致的输入不证明真的冻结、备份、恢复或写入。未调用 S00 writer，未更改现行v1含义，未切换任何真实数据权威。Excerpt仅参与分类/owner冲突检查，尚不支持其文件组。D1b/c 才实施持久IO、实际备份恢复和Provider/外部编辑验收。

## 验证记录

工具链固定 Flutter 3.35.7 / Dart 3.9.2、Java17；Android Host 由 bootstrap 同步。Robolectric 使用已校验的 Android13/15 本地运行库，资源测试保持启用。

| 检查 | 结果 |
| --- | --- |
| Flutter 全套 | 686/686通过，比 B10 基线增加20项 |
| AI关联 / 工作区入口定向 | 102/102、24/24通过（包含在全套中，不重复相加） |
| Analyze | 0 error、0 warning、62 info |
| Python | 354通过、8平台跳过（362总数） |
| 静态守卫 | 15/15通过 |
| Android/JUnit | 419/419通过，0跳过/初始化错误；含新增D1a 24项、Home 8项；Home定向8/8通过 |
| APK | 本地 `:app:assembleDebug` 通过；177,350,838字节，v2签名核验通过，证书与7018c90旧包一致；未作为新下载工件发布 |
| 真机/覆盖升级/真实SAF | 按用户安排延后，未执行 |

证据目录：`D:/Android/Builds/OmniFlow-b10-first-slices-20261028/`。`verification.json`绑定源文件hash与候选提交，`android-r3-results.json`保留最终JUnit明细，其他测试日志保留失败过程，不以旧报告补齐通过数。新源码与生成Host的209个Kotlin文件逐文件一致，`pubspec.lock`不变。

本地APK SHA-256：`9ca59872821c69a1d5ae747412721eb1d9d0e93c2a12d49aa7a285d47563187a`；签名证书SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。本地验证不是Actions上传工件，也不证明覆盖升级已验收。

过程中修正了 D1a 测试括号错误，以及 Robolectric 在测试间保留 TodoStore 单例导致旧 SQLite 连接指针失效的问题；后者只改测试隔离与清理，没有放宽业务断言或更改产品单例生命周期。早期KAPT执行失败的日志保留，重新同步后原生生产编译通过。

## 后续顺序与交付边界

1. I1b：持久 Router 草稿、退休请求保护、重启后查回执；完成后再接单次自动尝试。
2. I2b：持久失效/补偿、删除遮蔽、版本对账和时间边界刷新。
3. D1b：基于候选规范实现成组writer与最小真实备份/空工作区恢复；D1c完成外部编辑与Provider证据后，再进入D2隔离旧NOTE试点。

本候选不合 main、不执行真实旧数据迁移。原 `7018c90` Release 仍只证明旧B10包，不能用作本候选APK。若后续交付新APK，必须重新核对同提交构建、签名与上传；Actions工件配置保留3天，账户Runner/额度阻塞时如实记录。
