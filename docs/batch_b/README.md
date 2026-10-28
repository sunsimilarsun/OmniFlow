# OmniFlow · 批次 B 开发前置总控（v0.17.1）

**状态：PREPARATION_ONLY；这是开发协调文档，不表示 S00–S09 已迁移或测试通过。**
更新日期：2026-10-27。长期原则：单 App、模块隔离/按需初始化、用户授权开放文件、旧用户数据安全。

## 1. 实际 GitHub 基线（每轮重新查询，勿锁死）

| 来源 | 核对到的事实 | 是否可直接当作完整迁移 |
| --- | --- | --- |
| `main` | `ad958d2057d249be4ba738ac8f72ac4609b65bfb`；R2/R3 功能基线 | 否 |
| [S00 PR #92](https://github.com/sunsimilarsun/OmniFlow/pull/92) | `feature/s00-open-file-core-20261027` → main，Draft，`11847d45a1a4201cd6adee4d9385c1fbf640ba25` | 否；SAF 候选与提交链非全部模块权威 |
| [S01 PR #93](https://github.com/sunsimilarsun/OmniFlow/pull/93) | `feature/s01-markdown-file-catalog-20261027` → S00 分支，Draft，`424de40f8c669c5c9e4f885c0d1b7c85f6b6e346` | 否；新建独立笔记文件主存储，不等于旧 B05 已迁移 |
| [Demo PR #94](https://github.com/sunsimilarsun/OmniFlow/pull/94) | `docs/ui-demo-v0171-20261027` → main，Draft | 仅交互/文档，不是 Android 功能实现 |

`AGENTS.md` 目前明确 APK 工件的 Actions 上传与三天保留期要求；没有授权忽略 Android/SAF 风险的说明。此前有 R3 Windows Debug 构建记录，不能据此宣称后续 S00/S01 或批次 B 代码已编译、已真机通过。

原始用户材料：`OmniFlow_UI_Demo_v0.17.1_Compact_Search_AI_Fallback(1).html`、`OmniFlow_产品介绍与UI原型说明_v0.17.1(1).md`；对应新的 48px 视觉搜索框、图标式来源栏、明确指令审阅/普通问题 AI 对话兜底。这些是**产品验收规格**，不是 native 已实现事实。

## 2. 从今天起的启动次序

1. **S00 唯一 owner**：对照 `docs/batch_b/STORAGE_CONTRACT.md`，先回答 P0 物理文件权威、稳定外部 Markdown 与 immutable 版本历史如何一致；SAF Provider 是否足以证明原子提交、外部编辑分叉、撤权恢复。未完成不得发布“统一主存储已迁移”的契约。
2. **B1 可以并行**：S01、S02、S03-schema、S04、S05-R、S05-I、S06、S07、S08-H、S08-M、S09-status。原则上只交付**独立文件中的 codec/adapter/DTO/局部 UI + 测试源码**。S01 在原 PR #93 接续，不建立第二套 Notes；其余模块从最新 main 创建功能分支（或实际包含所需依赖的稳定分支），不得跨对话改写他人 branch。
3. **B2 有序接线**：S00 storage port 经明确批准后，模块才接用户授权 SAF 真实读写、状态迁移/停旧写入、索引重建、实际 UI；S03 做模块级真实恢复，S09 再连真实回执。B1 的编解码器不能冒充 B2 权威。
4. **B10 唯一集成 owner**：合流 Draft PR 与公共入口，接 Router→AI、Router/Browser 设置共享、内容/待办/笔记索引、Home 真实摘要、统一系统任务中心、内置模块开关；只在此阶段协调共管文件。未合流前不能向 main 提交 B 的功能代码。
5. **最终集中验收**：所有迁移和 B10 代码完成以后统一执行 Flutter、Kotlin、Room/Gradle、SAF Provider、旧库升级、APK、设备和跨模块恢复等测试。当前新增测试源码不等于已运行。

`docs/batch_b/task_manifest.v1.json` 是可机读的任务与锁表；`MODULE_OWNERSHIP.md` 是人工审查时的强制归属表。所有任务必须在 `docs/dev_handoffs/` 留下实际进度和 SHA。

## 3. 业务边界不可突破

- 用户文件：经 SAF persistable tree grant 才能访问，目标是用户自行选择的 `Documents/OmniFlow` **子目录**，不能假设应用在未授权时拥有裸路径读写权限。
- 业务开放文件是最终权威；Room/SQLite 仅允许保留必要的可重建索引、系统调度及迁移过渡层。当前已存在的 Room/SQLite 不可删除、清空或 destructive migration。
- 真实 B05 ContentKind = `WEB / RSS / NOTE / AI_SUMMARY / FILE_REF / MEDIA_REF`，**不存在 ARTICLE kind**。文章文件映射要基于来源/业务属性而不是凭空添加枚举。
- 不导出 API Key、Cookie、密钥引用、动作批准、系统 Widget ID、Media3 DownloadIndex/缓存、签名媒体 URL；网页脚本恢复默认禁用。
- Router 指定 App 处理失败显示明确错误，不自动兜底浏览器/另一应用；**AI 文字不识别时进入对话**是用户点击 AI 后的另一路流程。
- 无邮箱 OAuth/Gmail/Outlook 客户端开发。

## 4. 可立即开始与当前阻塞

| 范围 | B1 | B2 / 合并 |
| --- | --- | --- |
| S01 旧 Room→Markdown | 格式/旧记录枚举审计/独立 adapter，可以继续 PR #93 | **等待 S00 authority 协议** |
| S02/S04/S05/S06/S07/S08 | 独立 codec、版本约束、测试用例源码和必要受限 UI | **等待 S00 SAF writer/activation** |
| S03 | Manifest/schema、隐私白名单、dry-run 与依赖拓扑 | 等各模块内容格式稳定并能够校验完成度 |
| S09 | 可区分真实状态的只读 UI/状态 DTO | 等真实 Module receipt 与冲突/恢复 API |
| B10 | 先定义 UI/导航/任务 DTO，禁止抢占共管入口 | 等所需模块 adapter，唯一 owner 接线 |

先分别建立有代码或测试源码的独立 Draft PR；单独创建空分支**不等于完成切片**。若有同时修改共享文件的必要，先向本总控交接需求，不争抢所有权。

## 5. 强制报告格式

`模块 / 本轮功能切片 / 分支 / base PR+SHA / commit SHA / changed files / 静态检查与真实执行区分 / NOT RUN 项 / 数据安全风险 / 当前 Authority 状态 / 下轮第一步`。

不得报告“自动验收通过”“全量数据迁移成功”，除非真实执行并核对导出、全量源身份与来源链接闭包、文件回读、索引重建和旧写入冻结。见 `MIGRATION_ACCEPTANCE.md`。

## 6. 后续对话启动方法

将对应 v0.17.1 修订提示词交给新开发对话，并在末尾追加：

> 开始前读取 GitHub 最新 main、AGENTS.md、`docs/batch_b/README.md`、`STORAGE_CONTRACT.md`、`MODULE_OWNERSHIP.md`、`task_manifest.v1.json` 和本模块交接；B1 只碰本模块拥有的独立文件。B2 不得越过 S00 物理文件权威协议；每轮提交有效代码/测试源码和交接文档，推送独立 Draft PR，报告实际 SHA/未执行测试。不要更改 main/别的分支或清理旧数据库。

完整 v0.17.1 批次 B 提示词保留在用户先前交付的 ZIP；本仓库文档是后续对话可检索、可审查的统一前置契约，不能将新文档当成已经实现的 API。
