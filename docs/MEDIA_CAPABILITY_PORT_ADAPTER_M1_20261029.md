# Media M1 — MediaCapabilityPortAdapter 实现交接（2026-10-29）

## 基线与范围

- 基线：main 9c09323f7389854e58f10d468b7dbfc2b0b0ccae。
- 分支：refactor/media-m1-port-adapter-20261029。
- Core 公共 MediaCapabilityPort、MediaCapabilityProtocolV1、MediaCapabilityRouter 不改；Media 新增受信任 Adapter，实际复用原 Media3 播放、下载与缓存索引。
- source_owners.json 将 Adapter 列为 media；两个 bootstrap 同步源码和测试，模块独立 staging 根据归属清单纳入 feature AAR。
- 固定类名反射创建，不开放下载 DEX、任意类名或浏览器业务实现。

## 四项能力

| 能力 | 路径 | 限制 |
| --- | --- | --- |
| media.play | HTTP(S) → 私有 MediaPlayerActivity；offlineTaskId → 索引核实与 cacheOnly 严格离线播放 | ACCEPTED/opening 仅表示 Activity 启动调用成功，不证明 Media3 真正开始 |
| media.download | start/status/pause/resume/retry/cancel → 原 MediaOfflineDownloads / Media3 DownloadIndex | start 需要 confirmed=true；取消不删除已完成资源；异步指令只承诺已派发 |
| media.library | 启动原 MediaDownloadsActivity | 目前打开通用媒体库，尚未按 taskId/mediaRef 自动聚焦 |
| media.saved_candidates | 从原 DownloadIndex 读 exact URL 与同位置不同签名 query 的 completed 候选，游标分页 | possible 只是提示，不合并、不回源、不复用签名 URL |

只在成功回执中返回任务 ID、有限状态与缓存证据，禁止输出签名 URL、Cookie、Authorization、存储路径。请求头仅允许安全 User-Agent 和 HTTPS origin Referer；浏览器和媒体仍独立编译。

## 幂等与线程

- 每次写入操作先同步持久提交 fingerprint + STATUS_UNKNOWN tombstone，随后才派发副作用。真实回执持久化成功后才回复。
- 相同 idempotencyKey、相同 fingerprint 重放已存结果；不同参数返回 IDEMPOTENCY_CONFLICT。崩溃后 pending 保持 STATUS_UNKNOWN，不自动重试写入。
- 最多保存 4096 个幂等键，不淘汰在途防重复证据；达到上限拒绝新变更并返回 THROTTLED。
- Media3 DownloadManager 的 listSource 和服务命令仍由主线程驱动；索引扫描、缓存证据和持久日志写入在单独 Media IO worker 中进行。
- 状态与候选查询无写入、副作用，不需要 idempotencyKey；客户端收到 STATUS_UNKNOWN 后只能只读核验，不能自动补发新下载任务。

## 验证现状

- 新增 MediaCapabilityPortAdapterTest，覆盖 ABI、pending/replay、签名 URL 幂等冲突、 journal 脱敏、非法 URL 拒绝。
- OptionalFeaturePortsTest 新增 Media 适配器 ABI 断言；test_media_capability_adapter_wiring.py 核对归属、两份 bootstrap 和真实引擎引用。
- 本地 Kotlin 源通过轻量 Android/Media3 API stub 的语法编译；这不等同于 Gradle、Robolectric 或真机验收。
- 尚未运行完整 Flutter、Android Gradle、Core+Media APK/AAR、下载后台/网络/权限以及真机测试。未触发 GitHub Actions；未合并 main。

## 待办

- Browser 侧必须按 M1 协议真正调用 invokeMediaCapability，并测试缺失 Media 时的第三方播放器选用。
- 打开媒体库时 taskId/mediaRef 精准聚焦，以及播放启动后的真实 Session 确认，仍待接线。
- 独立装配 APK 并非 Split 安装工件；Core 已安装后动态追加 Media 需要单独完成签名、PackageInstaller、Split 与 Flutter UI 交付验证。
