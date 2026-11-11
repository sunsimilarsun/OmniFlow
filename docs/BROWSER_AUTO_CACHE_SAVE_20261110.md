# Browser / Media 0.5.0：默认完整缓存与自动保存

## 用户目标与实现

用户在 0.4.4 真实场景复测成功后要求：点击即播放并缓存整个视频，即使只播放开头后暂停仍继续缓存；点击保存后，缓存完成自动生成独立视频文件。用户随后明确回复“好的，开始”，批准实施。本轮仅本地开发、测试和 APK 构建，未运行 GitHub Actions、推送、创建 PR 或合并。

Browser 默认媒体操作已改为“播放 / 保存 / 更多”。播放立即交给配套 Media；开始播放后独立准备完整缓存，暂停播放和返回网页不取消缓存任务。“暂停缓存”是独立操作。点击保存先持久登记意图，缓存完成后自动导出；兼容 HLS/DASH 合并为 MP4，普通文件复用已缓存内容。未知文件格式不冒充 MP4。播放兼容回退和完整保存失败各自显示原因，缓存检查不阻挡可兼容的直接播放。

保存使用单候选 V2 operation=save，同签名且唯一启用的接收入口必须声明整数 PLAY_CACHE_EXPORT=1。旧版 Media 仍可接收普通播放，但保存要求配套升级。WEB 网页内部入口在同页只有一个可播放候选时可直接尝试，多候选只出现一次选择；不因同名或同页就断定为同一视频，也不把网页播放器清晰度复制给未经证明的资源。

## 缓存、请求上下文与恢复

播放与后台下载使用同一持久缓存和资源身份，实际播放开始后才登记候选的完整任务。等效旧上下文复用原身份；包含 Cookie、Origin、完整 Referer 等扩展上下文的资源隔离存储。上下文使用 AndroidKeyStore AES-GCM 加密并写入 noBackup 私有目录，重定向逐跳限制敏感请求头的来源范围。

普通 Range 资源复用已读字节。对于忽略 Range 的 HLS/DASH 分片，部分播放后暂停可能必须重新读取前缀；仅在校验器、最终地址和长度一致的条件下，允许有界顺序补齐，当前前缀上限 8 MiB。没有足够一致性证据则提示失败，不拼接不同版本，也不声称这种情况没有额外网络读取。DRM、直播或其他不支持完整导出的资源不承诺生成完整文件。

缓存准备记录、下载索引与保存意图均可恢复。重试携带当前候选上下文，恢复失败不会丢失已有缓存；确证缓存失败后保存转为可重试失败，不无限显示等待。损坏的保存记录显示错误并保留原数据，避免播放页面闪退或误清缓存。

## 保存与设置

API 29+ 默认保存到 Downloads/OmniFlow；API 24–28 首次选择并持久授权目录。保存队列处理等待、导出、发布、成功、失败及取消；完整字节写入并登记完成证据后才发布可见文件。重复点击复用记录；发布后进程退出可核对已有文件，避免重复导出。前台点击保存时启动后台服务，覆盖等待缓存到导出的过程。

已保存文件被外部删除或改变后，前台异步核对可提示重新保存；不覆盖或删除外部可见文件。导出失败保留缓存。自动缓存默认保留 7 天，可选择 1/3/7/30 天或不自动清理；仅清理本功能创建且完成的过期缓存，避开播放引用及待保存保护，保留旧手动任务和导出文件。沿用默认实际非计费 Wi-Fi、4 GiB 缓存上限和至少 512 MiB 可用空间保护，设置均可调整；这些是实现默认值，不冒称用户逐项指定。

## 本地验证

| 应用 | 构建 | 测试数 | 失败 / 错误 / 跳过 | Lint 错误 / 警告 |
| --- | --- | ---: | --- | --- |
| Browser | benchmark | 376 | 0 / 0 / 0 | 0 / 0 |
| Browser | debug | 376 | 0 / 0 / 0 | 0 / 0 |
| Media | debug | 312 | 0 / 0 / 0 | 0 / 91 |
| Media | benchmark | 312 | 0 / 0 / 0 | 0 / 91 |

Media 每种构建强制核对 11 项网络夹具案例，包含真实共享缓存暂停后继续完成、重复播放复用、非 Range 分片部分读取后补齐以及改变/缺失校验器拒绝、低空间兼容首播，另保留 HLS/DASH/AES-128 下载与离线合并回归。自动保存队列覆盖持久意图、重复点击、恢复、发布中断、缺失/改变输出和损坏记录等。构建脚本 Python 5 项已通过。

初轮缓存状态测试暴露了 Windows/Robolectric 的 AtomicFile 平台差异：API 35 实现使用 File.renameTo 覆盖已有目标，在此 Windows JVM 上失败并仅记日志，导致旧 QUEUED 状态被保留。已用字节码及实际 .new/ShadowLog 证据确认；测试层只对 rename 提供原子替换语义，其余文件写入与读取仍真实执行，生产 AtomicFile 未因此替换。失败日志保留，未通过跳过或放宽业务断言处理。

首次完整 Debug 运行记录了 9 小时 22 分的墙钟间隔，312 项中一个既有长 HLS 网络案例等待终态超时，其余 311 项通过；无法仅凭时间确认休眠原因。失败日志和 XML 保留于 `build-debug.log`、`debug-interrupted-xml/`。随后未改源码或超时条件，完整重跑；上表和最终 APK 证据对应通过的最终运行。

Browser 与 Media 的 4 份协议夹具逐字节一致。对实际 APK 重新核对包名、版本、哈希、v2 签名和证书；优化包不可调试，Media 优化 DEX 的 HLS/DASH 反射工厂另行核对。两款均使用既有本地测试证书，不代表生产签名或性能基准测试。

- Browser 本地分支 `codex/browser-auto-cache-20261110`，工作树 `D:/Documents/git/OmniFlow-browser-20261109`；构建源 `361350936c14240da57eedcc27770fe4e1c4238d`；输入指纹 `77358883dd5952480ae483c96d8d701735841a588dc9e6bcdc2b7589794d71b6`。
- Media 本地分支 `codex/media-auto-cache-20261110`，工作树 `D:/Documents/git/OmniFlow-media-direct-play-20261110`；构建源 `e9490fcfd197caceda3ce59baf7658051e8f696a`；输入指纹 `2d9d121dff417973b44f997d5f1bb17bed1319931f84761fa008b534478d6e9b`。
- Browser 独立审计：`D:\Android\Builds\OmniFlow-browser-auto-cache-20261110\verified-final2\delivery-verification.json`。
- Media 独立审计：`D:\Android\Builds\OmniFlow-media-auto-cache-20261110\verified-final3\root-delivery-verification.json`。
- 配套审计：`D:\Android\Builds\OmniFlow-browser-auto-cache-20261110\verified-final2\paired-delivery-verification.json`。

## APK

- Browser benchmark: `D:\Android\Builds\OmniFlow-browser-auto-cache-20261110\verified-final2\OmniFlow-Browser-0.5.0-dev-12-benchmark.apk`; 443042 bytes; SHA-256 `2f5cb5962b261be1de9296b60c440691bf4df834cad20c982f7b9265c0761745`
- Browser debug: `D:\Android\Builds\OmniFlow-browser-auto-cache-20261110\verified-final2\OmniFlow-Browser-0.5.0-dev-12-debug.apk`; 2468085 bytes; SHA-256 `7698274881acd706ea1e32a4d008b54d6d493554cbff9a53d71f601f97ad0731`
- Media debug: `D:\Android\Builds\OmniFlow-media-auto-cache-20261110\verified-final3\OmniFlow-Media-0.5.0-dev-debug.apk`; 9004584 bytes; SHA-256 `d585459929c5eb7e105de0d1e5265bdedc5a3cd97cf1fd689725be568d25114f`
- Media benchmark: `D:\Android\Builds\OmniFlow-media-auto-cache-20261110\verified-final3\OmniFlow-Media-0.5.0-dev-benchmark.apk`; 2252956 bytes; SHA-256 `d9ef94f239beddb746d948f6495c4b65d3f7e288ee56476fee0c8a7936789100`

## 尚待手机验收

本轮 ADB 检查未识别到手机。0.5.0 尚未安装，也未执行手机播放、熄屏或厂商后台恢复验收；0.4.4 的用户成功反馈不代替新版结果。Android 前台服务限制、厂商省电、重启后的即时恢复、实际目录提供方及真实站点解码仍需手机确认。

建议手机复测：两款一并保留数据升级；播放开头后暂停或返回网页，确认缓存继续到完成；缓存未完成时点保存，确认完成后 Downloads/OmniFlow 出现可独立播放的完整文件；再次播放确认复用缓存。系统强行停止应用不能承诺任务继续。
