# CredentialStore v1 — B06 / AI 共享接口

- 路径：`lib/src/security/credential_store.dart`；Provider 依赖 `CredentialStore` 抽象以便注入测试替身。
- `save(origin, kind, secret, headerName)` 在 Android 加密存储中创建随机 `cred_...` 引用，配置只保存引用。
- `resolve(ref, origin)` 限定同一 HTTPS 主机（443、无用户信息），域名变更后返回 null；不同账户必须使用不同引用。
- `delete(ref)` 仅删除指定引用，**不得全量清除**，也不接触旧邮件密钥。
- `CredentialKind.bearer` 注入 Authorization Bearer；`headerKey` 只允许显式白名单 Header；禁止用普通 Header 字段保存秘密。
- FlutterSecureStorage 与现有 legacy-mail 清理采用相同的非重置选项；密钥失效或 Android 恢复后无法解密时提示重新录入，不能清空配置。
- 日志、SharedPreferences、导出、错误 UI、缓存不允许出现令牌或响应正文。
- AI 模块可以通过此契约使用单独引用，但不得共享 B06 的 ref 或尝试枚举/解密其他模块的凭据。
- **待集成安全审查**：核验生成 Android Host 的 Auto Backup 排除规则和 Keystore 还原失败流程，确保备份不迁移不可恢复的密文；本分支不修改 Android 文件边界。
