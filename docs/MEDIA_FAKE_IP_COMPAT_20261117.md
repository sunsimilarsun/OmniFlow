# Media 0.5.2 域名 Fake-IP 兼容

用户报告安装 0.5.1 后播放失败，并询问是否与代理有关。USB 记录显示 Media3 泛化的 UnknownHost 错误；实际系统 DNS 返回 `198.18/15` 地址，旧播放/私有缓存 DNS 策略会在连接前拒绝它。公开 W3C 测试媒体域名也返回该段；未修改设备代理、DNS 或路由器。

版本：`dev.omniflow.media`，0.5.2-dev / 12。工作树 `D:/Documents/git/OmniFlow-media-direct-play-20261110`，分支 `codex/media-network-compat-20261117`。DNS 实现提交 `62ec27ee`，最终验收源码提交 `edf750fa` 同时保留原有临时 IO 中断语义，并调整恢复播放回归的取样时机。

新 `MediaPlaybackAddressPolicy` 区分域名解析答案与 URL 字面量。Browser V2 的直接播放、共享缓存回退、持久私有请求上下文及完整缓存/保存统一允许域名解析得到 `198.18.0.0/15`；回环、其他非公网/保留地址、直接虚拟 IP URL、不安全重定向和跨源凭据规则保持原限制。普通旧 `MediaHttpDataSources` 入口不属于本轮新 resolver 改动，Browser 自动有限探测也未改变。

错误保留 DNS_EMPTY / DNS_ADDRESS_REJECTED / DNS_FAILED / DNS_TIMEOUT / DNS_BUSY / DNS_INTERRUPTED 分类，通过 `PlaybackSessionOwner`、`MediaValidatedDataSource`、`MediaOfflineDownloads` 和 `MediaAutoCache` 传到用户提示。`OmniFlowMediaNetwork` 日志只含固定分类/错误码，不传异常文本、域名、查询、Cookie 或其他请求头。没有新增主线程 DNS；Trial 保留有界线程池和 2.5 秒准备解析上限，私有缓存 resolver 延续网络工作线程同步解析。

独立代码审查未发现边界阻断项。新增 7 项合成 DNS/响应回归；原有单 ExoPlayer、单缓存、播放即整片缓存、暂停释放前台片段锁并继续后台缓存、持久自动导出均保持。完整本地验收使用合成 HTTP 夹具，未访问用户页面的视频。

## 先前验收尝试

第一次验收使用了错误的夹具根目录，返回 HTTP 404 后停止；这是测试环境配置错误，该轮不作为产品结果。切换到既有生成夹具后，第二次 debug 运行 335 项，只有暂停后恢复位置断言失败；完整缓存及导出内容检查已经通过，但旧断言没有记录失败位置值，因此不能断言唯一原因是时序。

`edf750fa` 保留 4000..4999ms 的恢复位置范围，在真实 `onIsPlayingChanged(true)` 事件首次发生时记录位置和资源 ID，避免把等待后的自然播放进度当作恢复起点。原有 25 秒超时、1.5 倍速、同一播放器和没有新增 HTTP 请求等断言均保留。同时移除本轮在普通 IO 失败上新增的终态回调，使临时取消保持之前的行为；DNS 错误分类继续通过异常链传递。最终必须重新跑完两个变体，不能沿用第二次失败报告。

## 最终本地验收与交付

- 输出目录：`D:/Android/Builds/OmniFlow-media-network-compat-20261117`；`delivery-report.json` 状态 `PASS`。
- 两变体源码均为 `edf750fa4fad677b0d117096a5c2b7c51c87c02a`；155 项构建输入前后指纹一致：`da8ba72189a39014895d67b555a502278409dc0fc0555f43c774c721cde200e6`；54 份 canonical 源与最终生成源逐字节一致。
- debug / benchmark 各 335 项测试，0 失败、0 错误、0 跳过；12 项指定实际 HTTP 用例分别通过，覆盖缓存、暂停、导出及边界。各变体前置 9 项夹具服务测试通过。恢复播放的事件取样断言在两变体均通过。
- Lint 两变体均 0 错误、79 条既有警告。首次严格 ID 比对被两项重分类阻止：`org.json:json` 和 `org.robolectric:robolectric` 的已有更新提示由 `NewerVersionAvailable` 改为 `GradleDependency`；消息、文件、严重性、数量相同，项目依赖未改动。基线原件保留；最终验收仅允许消息/文件完全相同且旧提示等量消失的一换一重分类，其他新增仍拒绝。报告每变体显式记录 2 项 `lintReclassified`，没有改源码、删除警告或重跑已成功构建来隐藏差异。
- 优化 APK：`OmniFlow-Media-0.5.2-dev-12-optimized.apk`，2255948 字节，SHA-256 `56ae08e58679fb1f2f0a6bdb2be3d331d2fd085fce63abbe2fd953a71380a6e5`。
- debug APK：`OmniFlow-Media-0.5.2-dev-12-debug.apk`，9013680 字节，SHA-256 `1e86719e51d8dbdf0bd9c87358e515bb7eb54c34da6a9a71cf8153b7d1946adf`。
- 两者 v2 签名通过，沿用本地测试证书 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。不是正式发布签名，没有触发 GitHub Actions。

## USB 安装与验收范围

用户重新连接并允许 USB 后，2026-11-17 15:51–15:52（北京时间）对 Media 优化包及 Browser 优化包执行 `adb install -r`，两次均返回 `Success`。设备核实 Media 0.5.2-dev / 12、Browser 0.5.2-dev / 14；UID 和首次安装时间与安装前一致，未卸载或清除数据。

安装证据：`D:/Android/Builds/OmniFlow-playback-regression-20261117/installation-report.json`，状态 `INSTALLED_VERSION_VERIFIED`；同目录保留 `pre-install.json` 和两次安装日志。构建报告中的 `installedThisTurn=false` 表示构建检查阶段未安装，后续安装事实以此独立报告为准。

真机主动打开 W3C 测试网页被自动审批拦截（仅返回 `blocked by policy`），没有换渠道重试。没有访问用户页面的视频；真机播放/解码、暂停后后台缓存和最终保存仍待用户验证，不能把本地测试或安装成功当作该网页已可播放。
