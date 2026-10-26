# OmniFlow：GitHub 推送与 Batch05 推进记录

日期：2026-10-26。本轮已实际写入 GitHub 开发分支；未合并 main，未生成 APK。

## 1. 已发布提交

| 交付 | 提交 | 分支 | Draft PR 与审查基线 |
|---|---|---|---|
| Batch03 Player + Batch04 Home 完整组合 | `053565fe37e24dfed8bedd607a25f8fb826f6da0` | `integration/batch03-04-v012-20261026` | [PR #50](https://github.com/sunsimilarsun/OmniFlow/pull/50)，base=`build/batch02-v012-20261026` |
| B05-01a 内容库基础契约 | `d4773e3d766ffa37af9a20487b34cecf43f2dbd1` | `feat/content-contract-b05a-20261026` | [PR #51](https://github.com/sunsimilarsun/OmniFlow/pull/51)，base=上述 Batch03/04 分支 |

提交关系：`80abf2e → 053565f → d4773e3`。

#50 包含42个变更文件，组合两批正式源码、Host生成脚本、测试职责迁移、历史批次报告及整合说明。#51 单独新增9个文件、865行，方便分别审查。没有强推，没有改写 main 或 Batch02 分支，也没有接触用户电脑的未上传修改。

原批次报告中的“未推送”保留为历史ZIP交付记录；当前状态由Git提交、PR与 `docs/BATCH03_04_INTEGRATION_20261026.md` 说明。

## 2. 推送前后做了什么

核对固定提交对应的源文件blob，按顺序应用Batch03/04上下文修改，保留本地上传的Batch02编译修正。两份bootstrap共享修改同时保留；PowerShell的UTF-8 BOM和原脚本文件模式保留。旧媒体断言只迁移到owner/projection，不删除缓存隔离、显式保存、退出不停止下载等安全约束。

实际创建commit后推进独立分支引用并建立Draft PR；不以仅上传blob或tree冒充已经推送。新增B05源码及测试的Git blob均与本地交付文件哈希核对一致。

## 3. Batch05 本轮实现范围

已写 `ContentContract.kt`：稳定UUID、owner/sourceKey、保守URL身份、正文与标签校验、版本冲突检查、无变化不加版本、已读与收藏独立。

已写 `CjkTokenCodec.kt`：NFKC检索副本、单字/相邻双字编码、完整非汉字词编码、生成并绑定MATCH参数的协议、连续片段复核、输入和索引上限。

新增 `bodyCoverage=none/excerpt/full` 明确描述正文保存范围，避免RSS摘要被称为完整离线文章。该字段是对v3.0计划中正文完整性要求的显式细化，不是现有用户数据迁移。

SQL夹具真实执行了表/唯一约束/外键/事务/CAS和FTS4。它只是可运行契约，不是生产Room数据库；未接Android Host、Room/KSP、DAO、Flutter桥接和UI。完整来源关系、采集job、附件、分页、索引重建、迁移、备份恢复尚未实现。内容库入口仍不开放。

## 4. 本轮实际检查

| 检查范围 | 实际结果 | 不能扩大解释为 |
|---|---|---|
| Batch03/04组合的Player/Home/Host检查 | 91项Python通过 | 完整仓库或Android端到端通过 |
| Batch03/04纯逻辑 | 133个Kotlin场景编译执行通过（50+83） | 真机PiP/Widget通过 |
| Bash bootstrap语法 | `bash -n`通过 | PowerShell执行或Android构建通过 |
| B05领域规则与编码器 | 90个Kotlin场景编译执行通过 | Room已接入 |
| 跨语言向量 | 11组Kotlin生成输出与JSON夹具一致 | 全部系统Unicode行为一致 |
| B05宿主SQLite | 40项实际执行通过 | Android数据库迁移或内容库UI通过 |
| Flutter/Android Gradle/APK/设备 | 本环境未执行 | 不能借用户旧Batch02验收记为通过 |

详细日志在随附ZIP的 `evidence/`。本环境使用已有kotlinc-jvm 1.9.0/JRE21执行纯逻辑，与用户用于Android构建的JDK17是不同环境。SQLite实际版本见 `evidence/environment.json`。

## 5. 本地承接方式

后续使用Git分支审查，不再对已经包含这些提交的工作树重复应用旧Batch03/04 ZIP。最新B05分支按父提交包含前两批源码，但其新增内容仅为基础切片，不代表全量Demo完成。

本地有未提交或未上传改动时先比较整合，不能强行reset/stash/覆盖。Draft PR按依赖审查：#50先，#51后；若#50后续有编译修正，#51需要基于实际差异同步。发布前仍须既有本地工具链完成适用构建及集中设备检查。

## 6. 下一工作包

B05-01b：核对真实Host/Kotlin/Gradle版本后选择兼容Room/KSP；完善两平台新包同步；实现Room实体、DAO与按需数据库入口，并执行Android层事务/迁移测试。之后接采集、内容库列表/详情、中文检索与备份；不先开放没有持久化支撑的界面。

本轮不要求重复手测无关媒体站点，不新增邮箱，不改缓存身份，不自动合并主线。云端构建/工件未在本轮核验，不提供未经核实的APK下载地址。
