# OmniFlow R3a · 清理旧 B05 内容 UI，重接文件笔记保存（2026-10-28）

> 独立候选分支：refactor/r3-prune-content-ui-file-actions-20261028；基线 R2 cf2c362。
> 未创建 PR、未合入 B10/main、未执行 GitHub Actions。

## 修改
- 移除已退出的 B05 内容库、详情、编辑、Notes 列表、Room→SAF 迁移入口、旧候选目录、旧摘录以及仅对 B05 记录开放的 AI 内容处理页面；一并删除只针对这些不可达页面的测试。新文件笔记、S00、Router、Browser、Media、Todo、Home、AI 聊天不删除。
- Action Hub save_content 不再调用已删除的 Room MethodChannel。用户核对计划并持久化一次性动作审计后，向 Notes/Fresh 写入 Markdown；网页只存链接原文和 saved-link 标签，不冒充抓取全文。
- 从安全随机 ActionPlan ID 确定性导出 v4 UUID，审计仅保存 file-note:<uuid>，采用审计预留时间作为 createdAt；Provider 回执可疑时仅重读该文件 UUID 验证 SHA/版本，不发第二次创建。无 SAF 授权明确失败。
- Flutter DocumentsWorkspaceClient 删除已退出的 Room 迁移包装，保留 file-primary Notes 与通用 S00 客户端；删除不再可达的旧内容 ActionContextAdapter 分支。新增正常、回执丢失、权限及未知状态回归测试源码，以及已退出页面引用守卫。

- 保留在 RSS 信息卡片仍被调用的 `rssSourceKey` 及其测试：从旧 `content_capture_identity.dart` 移到 `services/rss_source_identity.dart`，原身份算法保持不变，只调整旧内容库相关错误措辞。

## 验证与风险
- 创建 Git 树前对字符串补丁唯一性、保留的文件主链及删除范围做静态核对。远端回读和分支状态在完成提交后核对。
- NOT_RUN：Flutter analyze/test、Android Gradle/JUnit/Robolectric、Python 完整套件、APK/签名、真机 SAF Provider/覆盖升级；新增测试未运行，不能声明构建成功。
- 目前仍保留旧 ContentClient、content_write、B07 AiTrace/OperationCheckpoint 及部分 native S01/S02 文件迁移内部工具，因为尚有源码或测试引用；后续逐组裁剪，不应误删用于新文件 SHA、Provider、恢复的数据安全实现。

## 后续
1. 在本地 Flutter 3.35.7/Android SDK 环境运行全量自动测试，修复编译及动作联动，再做真实 SAF 创建、未知回执和重启核对。
2. 精确审查旧 B07/Action/Workflows 的依赖闭包，删除剩余无效 ContentClient 和 S01/S02 迁移代码，保留安全校验组件。
3. 继续禁止未经用户逐次同意的 GitHub Actions；本分支不自动创建 PR 或合并。
