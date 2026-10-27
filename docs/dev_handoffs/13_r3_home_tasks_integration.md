# R3 Home × Tasks / Reminders / Memos 接线交接

更新：2026-10-27（本轮不执行编译、测试或设备验证）
模块边界：原生 Home 布局、只读焦点快照及 Flutter→Home 显式发布协议。本分支**不接管** B05 正文存储、R3 Todo/Reminder 调度、B09 系统动作或总控集成。

## 1. GitHub 事实基线与保护

- 仓库：`sunsimilarsun/OmniFlow`。本切片起点：R2 Draft PR #83 / `integration/r2-functional-acceptance-20261027` 的 `220ce70d75e784f5b79a9e32aeacfa6168f3686c`。
- 开始时 `main` = `3d148fadb9180a22b9fbe38c5f5661cfd6a789e9`，R2 尚未合入主线；本分支未对 main 或 R2 共享分支写入。
- 独立工作分支：`feature/r3-home-focus-cards-20261027`。
- PR #84 `feature/r3-v016-memo-markdown-20261027` 已负责 B05 的纯文本/Markdown 格式选择，**本分支没有复制**该实现。它也未完成 SAF 文件双向保存或专用 Memo 列表。
- `AGENTS.md` 中的 APK 工件规则只在构建交付阶段适用；按本轮用户要求未启动构建。

## 2. 本轮源码提交（已提交并推送；未运行测试）

1. `fc46357066c16d97d7f8670ac361dd11fc4a7d8a`：`HomeLayoutModel.kt`、`HomeLayoutStore.kt` 复用同一个原生 Home 布局持久层，新增今日待办／下次提醒／固定备忘三种卡片，支持添加、移除、跨页面移动、同页排序、半宽/整行与高度调整。保留原 App pin、第三方 Widget、绑定日志、revision CAS、AtomicFile。
2. `b6c2249608f7ca65045c8751203cf8b0d0d39161`：在既有 `HomeSnapshotStore` 增加严格、限长的 R3 数据投影，复用 SharedPreferences；`MainActivity` 仅在明确打开 Flutter Workspace 后接受 MethodChannel `updateHomeFocusCards`。不在 Home/Router 首帧打开数据库、Flutter、网络或计时器。
3. `cf65a1ce8b2e5062709c7881ed45de29b969538f`：`OmniHomeActivity` 显示待办计数/逾期、最近提醒、备忘标题/截断摘要；提供卡片管理 UI。未同步、已过期、已删除、授权失效均显示文字状态，不伪造完成。
4. `79d6719f611feac9dc46f97230f496c75e637738`：新增 `lib/src/workspace/home_focus_snapshot.dart`，供未来真正的 Todo/Memo Workspace **主动**发布小型只读投影；补充 Flutter 测试源码，修正 24 小时过期边界与 Kotlin long 范围。
5. `a5fb0e22deb948e61edd0a57a21cc7ee3d81622e`：修复 Dart 控制字符规范化正则，过量备忘快照明确拒绝而非静默截断，增加对应测试源码。

新增测试源码：`native/android/test/HomeContractChecks.kt` 追加布局／快照规则检查；`test/home_focus_snapshot_test.dart`。它们只是待执行用例，**本轮未运行**。

## 3. 数据契约与所有权

**来源真相**：
- TodoItem/ReminderItem 的真实 CRUD、提醒调度和通知必须由之后的 R3 Tasks/Reminders 模块提供。
- MemoItem 唯一身份是 B05 已存在的 `content_item.item_id` UUID；实际标题、正文、删除、SAF 授权由 B05/R3 Memo/Storage 模块提供。
- Home 只保留 placement（引用 ID、类别、宽/高、页面、顺序）与明确发布的有限文本投影；**不能向 Home 持久化完整 Markdown、网络响应、凭据或任务执行队列**。

**Flutter → Native**：`HomeFocusSnapshotPublisher.publish(HomeFocusProjection)` 使用现有 `dev.omniflow/router` channel 的 `updateHomeFocusCards`，payload 示意：

```json
{
  "schemaVersion": 1,
  "updatedAt": 1793100000000,
  "todo": {
    "status": "ready",
    "incompleteCount": 2,
    "overdueCount": 1,
    "upcoming": ["明天交作业"]
  },
  "nextReminder": {
    "status": "ready",
    "itemId": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
    "title": "课程",
    "dueAt": 1793190000000
  },
  "memos": [
    {
      "itemId": "11111111-2222-3333-4444-555555555555",
      "status": "ready",
      "title": "复习计划",
      "excerpt": "短摘要"
    }
  ]
}
```

- 状态限 `ready`、`missing`、`deleted`、`permission_lost`。非 ready 的 Todo 必须填 `incompleteCount=0`、`overdueCount=0`、`upcoming=[]`，非 ready 的 Reminder 的 `title=""`、`dueAt=0`，非 ready 的 Memo 的 `title=""`、`excerpt=""`。这些零值**不是**已完成数；前端以状态为优先显示。
- Memo 只读摘要限 12 项，每条标题 100 字符／摘录 140 字符；Todo 最多 3 条近期标题。投影长度总上限 8192 字符，更新时间毫秒值正数。
- 一张 Today Todo、一张 Next Reminder 分别在整个 Home 中唯一；同一备忘 ID 不重复固定。每页最多 6 张焦点卡，最大 5 页。现有 AppWidget 限额不变。
- Snapshot 缺失、损坏或超过 24 小时只展示“需要同步”；**24 小时 TTL 不是删除/权限撤销即时失效的替代品**。B05 删除、文件授权撤销、重建索引时必须主动重新发布 `deleted/permission_lost` 或撤销投影，避免敏感数据残留。
- Home 布局 JSON 采用惰性 schema v2→v3：仅第一次添加 R3 卡片时升级；原 v2 不强制重写。原子保存与 revision CAS 保持。降级到不支持 v3 的旧 APK 会拒绝解析新版布局（但应保留原文件），**没有做降级兼容验收**。

## 4. 当前实际缺口（不能报告为完成）

1. **真实来源生产者未接入**：暂无 Todo/Reminder 数据表、提醒调度或 B05 备忘列表投影发布；如果只有本 PR，Today/Reminder 卡只会显示“尚未同步”。Memo 必须先有真实 `ready` 项的投影才能从 UI 固定。
2. **精确详情跳转未接入**：目前点击 R3 卡片只打开管理菜单，界面明确写着“内容详情入口待接线”，不应报告为 TodoItem/MemoItem 精确导航已完成。后续需扩展 UI 导航参数并校验 UUID；不得把用户任务操作塞入只传目的地的 `WorkspaceLaunchMailbox`。
3. **任务中心分组未接入**：Home 的“任务中心”模块 tile 在当前源代码仍禁用。须基于真实三种不同数据源分组：人为 Todo；系统下载/刷新任务；AI 工作流。下载不可打勾，B09 外部应用仅“已打开/待外部确认”而非完成。
4. **多来源入口未接入**：浏览器、RSS、内容库与 `ACTION_PROCESS_TEXT` 中显式“保存为备忘录／创建待办／设置提醒”的真实预览与提交仍缺；跨应用动作必须继续采用 B09 Action Hub 显式确认。
5. `Documents/OmniFlow` 及 `Notes/*.md/*.txt` 的 SAF 授权、位置切换、持久 URI、重启恢复及冲突协调属于 R3 Storage/Memo 的独立功能，不在本切片中；也未恢复邮箱功能。

## 5. 集中验收清单（本轮执行数 = 0）

用户明确要求先完成全部功能后由 `00` 总控统一测试。本轮**未执行** Flutter analyze/test、`flutter pub get`、Kotlin/JUnit、Room/Gradle、Python、Android 构建或设备安装，不能宣称通过。

统一验收应覆盖：
- 旧 Home v1/v2 迁移至 v3 添加卡片；应用固定项、第三方 Widgets、AppWidget ID/绑定日志、删除最后一页保护、大小及跨页调整、重启/未解锁加载；
- Flutter Publisher DTO → native channel → Home snapshot → 设备 UI 全链路；非法 ID/超限/损坏快照不擦掉其他 Home 数据；删除、授权撤销、24 小时过期状态；
- 首帧耗时与 Flutter、Room、WebView、媒体服务懒加载；原有 RSS、信息卡、Widget 和搜索手势不能回归；
- 真正 Todo 创建/完成/逾期、提醒通知与点击精确实体、设备重启调度、Android 版本及通知权限；
- 备忘录 Markdown/纯文本、SAF 切换与回退、外部删改、来源定位、B09 确认边界；
- R2 PR #83 尚缺的全仓/Room v3/Android/同签名安装基线验收仍要先过。

## 6. 下一轮第一步

1. 先与 R3 Tasks/Reminders 和 R3 Memo/Storage 模块约定**谁负责主动发布投影及删除/撤权即时清理**；复用这里的 DTO，不另建 Home DB。
2. 在真实 Todo/Memo 的稳定实体 ID 与按需读取接口存在后，接线卡片点击的精确详情导航；再分组构建真正的任务中心，最后接 browser/RSS/Content/PROCESS_TEXT 显式入口。
3. 总控审查 PR #83 → R3 功能 PR 的依赖关系后统一集成；在此之前保持 Draft，不覆盖 main，不把未测代码当成验收交付。
