# Batch B · v0.17.1 UI / Workflow Parity Acceptance

基准材料：用户提供的 `OmniFlow_UI_Demo_v0.17.1_Compact_Search_AI_Fallback(1).html`、`OmniFlow_产品介绍与UI原型说明_v0.17.1(1).md`。**HTML 完全离线且数据是示例；此文逐条要求 Android 实现，不能用 HTML 行为冒充真机验证。**

## P0-UI：搜索与 Router / Browser 共享偏好

| 规格 | 唯一 owner / 接线方 | 可检验结果（最终设备测试前由对应模块提交测试源码） |
| --- | --- | --- |
| 搜索框视觉高度约 48px | S05-R + B10 Router 原生入口 | 在 Android 用 dp/insets/字体伸缩适配而非硬编码 CSS px；最小交互目标≥44dp，左右源图标/输入/清空/AI 均可触达；中文 IME 不遮挡结果 |
| 当前来源只显示左侧图标 | S05-R | 不再在同一框下方重复显示来源名称，来源身份需给无障碍 label/提示，不因隐藏文字而无法识别 |
| 底部浮动来源栏可选“显示图标+名称 / 仅图标” | **S05-R 是唯一偏好所有者**，S06 Browser 是只读消费者，B10 公共接线 | 两处 UI 使用同一键与同一开关；默认有名称；点击目标一致、横滑正常、图标变化即刷新；非敏感 JSON 导出恢复字段完整 |
| 原生应用搜索汉字/拼音/首字母、联系人/日历按需授权 | S05-R 基于主线已有 `NativeLocalSearch` / `NativeTodoSuggestions`，B10 验收 | 不写第二套输入法/搜索引擎；IMEs composing 与回车、快速连续输入取消过时结果 |
| 指定目标 App 打开失败 | S05-R + B10 | 原地准确报错，**不自动切换浏览器/别的 App**，用户保留复制 URL、改规则选择权 |

## P0-AI：按用户显式点击分流

按钮只在用户点击 AI 后工作：`输入文字 → 明确支持的指令? → 审阅目标/参数/权限/确认 → 受控执行`；不识别为支持指令则进入既有 B07 Chat，**带着同一段原输入作为待发送问题**。不可把问答强行变成 B09 系统动作。

- **S07 owner**：提供有限可审核的 `RouterAiHandoff` **目标 DTO**（名称待协商，不是当前已有接口）与支持指令白名单、`classification=known_command / ordinary_question / needs_clarification`、ID/idempotency；不依赖模型作无限自由动作推断。
- **B10 owner**：只接真实 B07 Chat/Action Hub，而非模拟成功。AI 未配置、账户/网络错误、无模型、发流取消、连续双击、跳页、进程恢复必须保证草稿可找回。单次点击不发生重复发送；成功才清理待发送草稿。
- 指令已识别：显示原文、目标、参数和要求的权限，用户确认后才执行；授权不自动复用过时确认，失败保留原目标和错误。
- 指令未识别：普通提问进入聊天，不开 Intent、不访问 Accessibility；首个发送必须遵循 B07 已有流式/取消协议，不重复存储明文 API Key。
- 低优先扩展（超出 Batch B 核心）：无限自然语言任务规划、后台自主操作或跨 App 无障碍“代点”。

## P0-Notes / Todo / Documents：产品体验不能退化

- Notes：保留已实现 B05 标题/正文搜索、Markdown 编辑/预览、归档；v0.17.1 还要求分类/置顶/备忘关联提醒等体验。迁移完成前**同一用户不能被迫分辨新旧两套笔记**；B10 统一入口只能在文件 Authority cutover 后真正使用同一数据源。
- Todo：复用主线 SQLite `TodoStore` 已有清单、优先级、无日期、子任务、重复、指定时区时间、提醒授权；S04 负责业务 JSON 与 ICS 映射、提醒重建，不让文件迁移丢失 parent/recurrence。
- User Files：由系统 SAF 授权的目录与文件管理；显示每个模块授权、文件数、冲突、容量和 migration stage，只有真实回执才能显示完成。用户明确触发导入导出；同名文件不自动覆盖旧实体。
- 保留前一版本界面中媒体播放/保存分离、Browser 手势/用户脚本、RSS 文件夹/已读与 Home Widgets 的已有功能；B 的存储改造不得无谓重写。

## P1-Integration：跨模块导航和任务状态

- Router 搜索可访问已切换的 file-primary Notes/Articles/Todo 摘要；点击实体必须使用**原有稳定业务 ID** 精确打开，不重新靠字符串猜测。来源删除/撤权/恢复会使派生缓存与 Home/AI 引用明确失效。
- Home 数据由 Todo/Memo/Info 来源主动推送只读有限投影，缺失/过期/被删/撤权要显示真实状态，避免残留私密摘要；不得在桌面首帧扫描 Documents。
- Task Center 展示系统下载、刷新和 AI/操作检查点：定义 `type + stableId + state + source + progress + failure + allowedActions`。个人 Todo 是**另一类业务事项**；媒体已下载不等于 AI 已执行，外部 App 打开不等于外部任务完成。每类任务状态应从自身已有权威运行时/索引推送，不能从静态 HTML 假造。
- 内置模块启停只控制入口与按需初始化；不得因隐藏 UI 删除用户文件、原下载缓存、密钥或迁移状态。第三方插件安装/卸载仍属 P2。

## 执行证据约定

B1 各模块写对应 DTO/codec 与模拟外部失效/权限错误的**待执行测试源码**，交接标记 `NOT RUN`；B10 集成后由最终验收在真实 Flutter/Kotlin/SAF/设备上执行。Demo PR #94 只用于交互对照，除非它后续包含真实 Android 源码，不代表以上任务已实现。

**反例**：仅在 Router 画一个 AI 按钮/弹出“已执行”、仅在页面写“导出成功”或从文件重新渲染一个静态卡片均不能视为本协议的达标证据。
