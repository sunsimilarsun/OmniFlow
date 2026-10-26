# OmniFlow 信息卡片 2.0 / 通用 API 数据源与 Codex 额度接入设计 v1.0

> 日期：2026-10-26。阶段：**设计候选，未开发或验收**。参考基线：integration/consolidate-and-mail-login-20261026（基于 fb9c2364ce49a87c49e437a2baca739f9144f589 创建文档分支）；最终实施必须重新核对目标分支 HEAD。本文不承诺 Codex 已能通过 Android 直连获取额度。

## 0. 决议摘要

1. OmniFlow 继续采用单 APK、单原生 Router；API 信息系统**只在用户打开信息面板时按需初始化**，不进入 Router 首帧。
2. **数据源、认证、标准化指标、展示卡片四层解耦**。一个数据源可服务多个指标/卡片；相同数据源只发起一次请求。
3. 先交付受限、安全的 HTTPS JSON API 通用能力，保留已有热榜、RSS/Atom、手动额度、文字卡片与旧配置。
4. Codex 的目标是 Android 独立展示“五小时余量、每周余量、重置时间”，**Windows 桥接不是必需组件**；但正式上线前必须验证官方支持的手机授权与额度读取路径。
5. 官方 Sign in with ChatGPT 开源 OAuth 授权的已公开用途是获得允许的 Responses API 访问；**不能推断此 token 可调用 ChatGPT backend-api/wham/usage**，更不能将网页 Cookie 当作正式接入方案。未完成权限验证时，只显示“尚未支持自动读取”，不得显示假额度。
6. 通用 HTTP API 不为 Codex 打开任意本机/内网地址请求或突破密钥安全约束。

## 1. 当前代码事实

参考文件：
- lib/src/services/info_cards_repository.dart：InfoCardKind {hotlist, quota, note, feed}；InfoCardConfig、InfoCardSnapshot；公开 HTTPS GET、JSON 字段路径、RSS/Atom、缓存及安全地址校验。
- lib/src/pages/info_cards_page.dart：信息中心卡片列表、编辑、排序、手动刷新、按需过期刷新。
- test/info_cards_test.dart：JSON 提取、RSS 解析、手动额度及安全地址规则。
- lib/src/services/read_only_mail_service.dart 与 pubspec.yaml：邮箱方向已经依赖 flutter_secure_storage；可复用存储基础设施，但不得共享邮箱凭据或其 key。
- docs/INFO_CARDS_MVP_20261025.md：最多 12 张卡、默认 15/30/60 分钟或手动刷新；Router 首帧不加载 Flutter/HTTP。

当前不足：
- 卡片与其请求配置绑定，缺少独立 Source/Metric 复用关系；
- 网络仅支持公开 HTTPS GET，无自定义认证、JSON Body、POST；
- JSON 路径只支持点路径，计算映射受限；
- 快照模型主要为 remaining/total/items，不能完整表达不同周期的剩余百分比与重置时间；
- 没有 Codex 专用认证/协议实现；尚无“Android 直连额度已通过测试”证据。

## 2. 模块边界

数据流：

    InfoHub / Home 的缓存视图
            ↓
    InfoCardRenderer (quota / list / text / combo)
            ↓
    MetricRepository (缓存、去重、刷新、状态机)
            ↓
    InfoSourceRegistry (http_json / manual / feed / codex_prototype)
            ↓
    RestrictedHttpClient + CredentialStore + MetricExtractor
            ↓
    经允许的外部 API / 本地手工快照

注意：
- 原生 Home 如果展示卡片，只能读取精简本地快照；不得首帧进行 DNS、网络、OAuth、凭据解密和 Flutter 初始化。
- RSS 读取与已有解析器保持共用，禁止新增第二套 Feed 管线。
- Codex Provider 仅负责协议适配和标准化，卡片 UI 不应包含认证、HTTP 或 RPC 细节。
- 请求器抽象应可注入 MockClient，避免依赖真实账户进行单测。

建议路径（实施时以现有目录结构为准，逐步迁移而非整体重写）：
- lib/src/info_sources/models/{info_source,metric,metric_snapshot}.dart
- lib/src/info_sources/source_registry.dart
- lib/src/info_sources/restricted_http_client.dart
- lib/src/info_sources/credential_store.dart
- lib/src/info_sources/metric_extractor.dart
- lib/src/info_sources/metric_repository.dart
- lib/src/info_sources/providers/{http_json,manual,codex}.dart
- lib/src/pages/info_sources_page.dart
- lib/src/widgets/quota_combo_card.dart

## 3. 数据模型 v2（示例，不含真实凭据）

使用 Source、Metric、Card 的稳定 ID 关系；保留现有卡片顺序、最多 12 张限制（源数单独限额，以测试结果确定）。

~~~json
{
  "schemaVersion": 2,
  "sources": [
    {
      "id": "src_demo",
      "type": "http_json",
      "name": "示例余额",
      "request": {
        "method": "GET",
        "url": "https://example.com/usage",
        "headers": {"Accept": "application/json"},
        "authRef": "cred_demo"
      },
      "metrics": [
        {"id": "remaining", "type": "number", "path": "$.data.remaining"},
        {"id": "total", "type": "number", "path": "$.data.total"}
      ],
      "refreshMinutes": 30
    }
  ],
  "cards": [
    {
      "id": "card_demo",
      "kind": "quota",
      "title": "账户余额",
      "sourceId": "src_demo",
      "metricIds": ["remaining", "total"]
    }
  ]
}
~~~

要求：
- 配置 JSON 只存储 authRef，绝不写入 Token、Cookie、Authorization 实际值。
- v1 legacy point path 例如 data.items.0.title 保持兼容；迁移时可以转成 $.data.items[0].title，转换结果必须等价。
- MetricSnapshot 包含 sourceId、accountId?、fetchedAt、expiresAt?、status、metrics、errorCode?；仅持久化提取后的有限展示值。
- 统一指标类型：number、percentage、quota、datetime、text、list、status。percentage 范围 0~100，重置时间明确时区。
- 缓存 key 与凭据 key 独立命名空间；多账户数据绝对隔离。

## 4. 通用 HTTP API v1 请求能力

### 必需
- GET、POST。
- HTTPS；默认仅 443，非标准 TLS 端口是否支持应在审查后决定，首期沿用现有限制。
- 自定义请求头：允许 Accept、Content-Type 和其他白名单字段；禁止 Host、Content-Length、Connection 等受保护字段；Authorization 由 CredentialStore 单独注入。
- Query 参数、JSON Body、Bearer、API Key（header 方式）、None；Basic 认证不是首期必需项。
- 单次请求超时、总时限、响应大小上限、取消请求；默认不跟随跨域重定向，首期可以完全禁用自动重定向。
- 返回 Content-Type 与 JSON 类型校验。HTTP 401/403、429、5xx、超时和解析失败有不同状态。
- 按 Source 去重的并发刷新，用户主动刷新优先；后台轮询默认不存在。

### 字段提取
- 支持现有点路径及受限 JSONPath 子集：$.a.b、$.items[0].value，不引入脚本执行/Javascript eval/任意函数。
- 声明式映射：读取数字、百分比上限校验、100-x、x/total*100、单位换算、Unix 秒->本地 datetime。
- 不自动猜测字段或单位；数值无效、字段缺失、零分母必须报告错误，不能显示 0% 假象。
- 支持“测试连接并预览结果”：仅显示脱敏后的提取字段，不持久化原始响应。

### 安全约束
- 保留 DNS 解析后的私网/环回/保留地址拒绝、TLS 证书校验、连接地址固定、重定向拒绝、响应体限制，防止 SSRF 与 DNS rebinding。
- 不允许 URL 中携带敏感查询参数；凭据必须受 Host 绑定。编辑域名后旧凭据不得直接沿用。
- 凭据使用 Android Keystore 支持的加密存储（优先复用现有 flutter_secure_storage）；Android 备份排除和还原失败有明确恢复流程。
- 日志、异常、导出、截图预览不出现令牌；签名 URL 需要脱敏。
- 禁止通用 API 通过任意 HTTP 请求执行本地命令、文件读写、任意 RPC 或 WebView 注入。

## 5. Codex Provider 设计

### 5.1 数据目标
- rateLimitId，账户或 workspace 标识（仅用非敏感展示 ID），displayName、lastFetchedAt。
- fiveHour.remainingPercent、fiveHour.resetAt、weekly.remainingPercent、weekly.resetAt。
- 允许多个独立 limitId，默认仅选择用户指定的 Codex 限额，不混合其他限制。
- 可选 balance/credits 仅在服务端可靠提供时展示，不用它推算套餐额度。

### 5.2 解析规范
参考 Codex app-server v2 GetAccountRateLimitsResponse：
- 读取 rateLimitsByLimitId 中指定的 limitId；缺失时回退 rateLimits，但不可将不同限额拼接。
- 对每个 primary / secondary 按 windowDurationMins 识别：300 分钟 = 五小时，10080 分钟 = 七天。不可默认 primary=五小时、secondary=每周。
- remainingPercent = 100 - usedPercent，校验 0..100；缺失或未知周期 => unavailable 而不是 100%。
- resetsAt 是 Unix 秒或 null；null 显示“重置时间未提供”，不推算。
- 状态区分：ready、partial、unavailable、authRequired、forbidden、stale、error。
- 服务端可能还有访问限制状态，不能只凭百分比断言请求一定可用。

### 5.3 Android 认证验证门槛（研究项，不得先承诺）
1. 核对官方 Sign in with ChatGPT 面向开源应用的身份与 Responses API 授权范围，验证 Android 上的回调模型（官方说明使用 127.0.0.1 HTTP loopback + PKCE），不得直接套用邮箱现有自定义 URI 回调。
2. 验证用户授权、OIDC state/nonce/签名、客户端 ID 保存、Token 轮换与撤销处理；按文档实现。
3. **关键硬门槛：找到官方明确允许的额度读取调用路径，并用真实已授权账户验证五小时和周限额**。授权可推理不等于授权读取 ChatGPT backend-api；OpenAI 官方开源推理指南明确要求请求公共 Responses API，不得将该授权用于 backend-api。
4. 如果没有可用、允许的额度 API：Provider 保持 unsupported；正式界面提供“打开官方使用情况页面”或手动额度，不要求用户抓 Cookie、复制会话令牌，也不将内部接口当成正式稳定产品能力。
5. 如研究非公开内部接口，仅作为独立安全/兼容性调查记录；不混入通用 HTTP Provider，也不将其作为默认实现。
6. Windows 侧桥接只保留为未来可选适配器，不属于本轮 MVP 的依赖或交付。

### 5.4 不同套餐
不要将 SIWC 文档的 ChatGPT plan usage 限制与 Codex 全部限制简单视为同一个指标。比如 SIWC 文档提到 Plus 的五小时共享限制，Pro 不适用该具体限制；Codex 额度必须依据实际响应窗口决定是否显示。

## 6. 界面信息架构

设置 -> 信息中心
- 页头：我的卡片 / 数据源管理 / 刷新（仅刷新可刷新的已启用源）。
- 卡片区：复用旧热榜、RSS、手工额度和文字卡；新增“组合额度卡”。
- 数据源管理：列表显示来源类型、名称、授权状态、最后刷新时间及操作菜单。
- 添加源向导：
  - 简单：公开 API、手工额度、RSS、Codex（在权限验证前显示“研究中”，不可假连接成功）。
  - 高级：请求方式 / URL / 认证 / Body / 字段提取 / 数据预览 / 保存。
- 源编辑时先测试，再确认保存；原快照保留至新配置成功加载，避免旧异步刷新覆盖新结果。

Codex 组合卡展示：
- 标题 Codex、账户别名（非敏感）、数据状态；
- 五小时余量：数值、进度条、重置时间；
- 每周余量：数值、进度条、重置时间；
- 底部最后同步时间、刷新入口；
- 仅返回一个窗口时另一项显示“未提供”，并允许隐藏空窗口；
- 授权失效/断网时展示清晰状态，旧百分比必须标注“上次同步”；
- 无可用官方授权方式时显示不支持/待接入，不提供误导性登录成功状态。

## 7. 缓存与性能
- 默认打开 InfoHub 时先读取缓存，再执行 TTL 检查；可选仅手动、15、30、60 分钟。初期不得按 30 秒刷新或常驻后台。
- 同一 Source 多 Card 复用一次网络请求；单账号单飞并发，防止重复刷新和 Token rotation 冲突。
- HTTP 429 按 Retry-After 与有限退避；断网不擦除最后成功快照。
- 不影响 RouterEntryActivity 的首帧、输入法弹起、透明窗口及 Search 路由；原生 Home 只读取大小受限快照。
- Token 不得放入 Widget、通知和 Home 的本地可公开数据。

## 8. v1 -> v2 迁移
- 读取现有 omniflow_info_cards_v1 和缓存；生成有稳定 ID 的 Source 与 Card；先校验后写入 v2 key。
- 保留原始配置直到新版本验证通过；不改变旧 key 的既有内容。
- 旧热榜/RSS、OPML、文件夹/已读、手动额度、卡片顺序与最大数量规则保持兼容。
- 编辑/删除/刷新时使用 sourceId、cardId、configVersion 防止 race 与旧异步结果覆盖。
- 不接触 Router 规则、邮件账号、下载任务及媒体缓存。
- 升级故障不清空数据；显示导出/恢复诊断，不建议卸载应用重试。

## 9. 开发切片与退出条件

### PR-A 数据模型（可立即开发）
新增 Source/Metric/Card v2、v1 迁移与测试；旧 UI 功能保留、迁移幂等、旧缓存可读。
### PR-B 安全 HTTP（可立即开发）
GET/POST、安全请求头、凭据引用、安全网关、JSON 映射与 Mock 测试；公共 HTTPS 测试源真机成功。
### PR-C 来源与卡片 UI（可立即开发）
源管理向导、测试预览、统一状态与组合卡；异步关闭/导航无崩溃。
### Spike-D Codex Android 官方认证及额度授权（**研究，不默认合并到发布版**）
提供协议审查、最小 PoC、Android 回调与 token 生命周期测试；是否存在官方允许的额度接口列出明确结论和证据。未通过门槛时保持禁用状态。
### PR-E Codex Provider（仅 Spike-D 成功后）
按官方允许的协议接入真实五小时/周数据，完成授权/离线/多账户测试。失败不发布此功能。

拆分实现，避免与正在进行的 Mail OAuth、RSS 生命周期、媒体和 Router 优化混改。合入前重新检查目标分支冲突。

## 10. 验收矩阵

| 类别 | 场景 | 必须满足 |
| --- | --- | --- |
| 兼容 | 旧 RSS/热榜/手动卡片升级 | 数据、已读、排序不丢失 |
| API | GET、POST、Bearer、JSON Body | 可完成受信 API 查询且解析准确 |
| 安全 | 私有 IP、域名变化、DNS 重绑定、HTTP 跳转、过大包 | 拒绝危险请求，凭据不泄漏 |
| 凭据 | 失效、轮换、Android 备份恢复 | 稳定失败并可重新授权 |
| 解析 | 路径错误、null、NaN、零分母 | 不显示伪造余额 |
| Codex | 返回 300 / 10080 分钟窗口 | 两种余量识别正确 |
| Codex | 只返回其中一种或未知窗口 | 显示缺失，不猜测 |
| Codex | 实际账号权限不足 / 403 | 不绕过或反复重试 |
| 生命周期 | 快速开关 InfoHub、并发刷新、编辑卡片 | 无 Flutter InheritedWidget 销毁断言 |
| 性能 | Router 冷启动 | 不执行信息网络、OAuth、Flutter 初始化 |
| 媒体 | 旧下载/缓存 | 不受影响 |
| 交付 | CI + Debug APK + 真机 | 提供对应 commit、测试记录、校验值 |

建议检查命令：
- flutter pub get
- flutter analyze
- flutter test
- Android Kotlin/JVM tests
- flutter build apk --debug
- 真机覆盖安装回归（RSS、邮件、路由、媒体）

静态通过不代表真实 Codex 账号接入成功。

## 11. 官方依据和风险声明

- OpenAI 开源 ChatGPT 登录快速入门：https://developers.openai.com/siwc/quickstart
- 开源 OAuth 注册及回调：https://developers.openai.com/siwc/token-sharing-open-source/sign-in
- 官方说明支持的推理接口与禁止指向 backend-api：https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
- OAuth token 生命周期：https://developers.openai.com/siwc/token-sharing-open-source/token-reference
- Codex app-server 额度响应结构：https://github.com/openai/codex/blob/main/codex-rs/app-server-protocol/schema/json/v2/GetAccountRateLimitsResponse.json
- Codex backend 限额服务端路径实现：https://github.com/openai/codex/blob/main/codex-rs/backend-client/src/client/rate_limit_resets.rs

本文件是设计与验收规格，不代表已取得 OpenAI 特别授权、真实额度 API 的公开第三方可用性、CI 通过或已交付可安装 APK。
