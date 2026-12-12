# Browser 0.5.5：目录预览入口与动态音频识别

源码提交：`299a73f22d2d953df2d07c374551d64dcd7d8c6e`。本地构建：`LOCAL_WINDOWS_BUILD_PASS`。

用户反馈 0.5.4 在排行榜目录未打开文件时没有识别，打开后识别也不稳定。0.5.4 的主文档音频回调修复是局部修复，不代表这条实际网页路径已通过验收。

## 核实的页面结构

- 排行榜是 OpenList 目录页面。初始 HTML 是加载应用的空壳，目录链接为标准 a[href]，点击先切换 SPA 文件预览路由。路径后缀是 .m4a 不表示响应体就是音频。
- 音频预览采用 APlayer：通过 document.createElement("audio") 创建节点，未插入 DOM；当前曲目的 src 使用 raw_url，其余曲目使用已有直链生成函数。普通 DOM 查询无法直接发现这个节点。
- 证据仅来自有大小与 MIME 限制的公开 HTML/JavaScript 读取；没有请求目录 API、获取媒体、播放或导出用户页面内容。
- 本地证据：`page-fetch.json`、`page.html`、`Layout.js`、`store.js`、`List.js`、`previews.js`、`audio.js`。实际引用的公开脚本为 [List](https://www.iasmr.org/assets/List-CEftdRT4.js) 与 [audio](https://www.iasmr.org/assets/audio-B2C2pWsh.js)。

## 实现

- 独立识别页面音视频文件链接，最多 40 个、32 KiB，显示“打开预览”。预览入口不放进 MediaSniffer，不自动核验、保存或发送给 Media；真实播放地址被观察到后按原播放流程处理。
- PAGE 发起的精确导航保留预览身份：主 GET 和 Performance 后缀不能将预览页重建为音频。只有当前顶层实际媒体元素指向该精确地址才释放预览限制，并复用已观察的真实 GET 上下文；普通输入的直链行为保持。
- 页面完成、SPA 路径切换、手动检查后前台补扫最多 20 秒；自动核验关闭不再同时关闭被动发现。后台、切标签、导航和销毁会取消对应补扫。
- 来源文档按 Unicode/百分号编码等价比较，保留已登记文档的稳定表示；实际请求 URL 和签名参数原样保留，保留字符、查询顺序不解码或重写。
- 切换路由前早到、且完整 Referer 精确匹配新同源路径的请求，可在新导航代次重新登记；已知 iframe、仅源站 Referer、跨域及过期证据不迁移。非 GET 保持负向证据，旧 Cookie/Authorization 不迁移，播放时重新读取目标 Cookie。
- SPA 切换后跳过保留的 Resource Timing 记录，防止把上一首歌曲归到新页面；此时仍收集新原生请求和当前媒体元素。
- Media 保持已安装的 0.5.3-dev / 13，未修改其完整缓存、暂停继续缓存和保存后自动导出流程。用户此前“下载缓存没问题”是用户报告，不扩展为本轮独立文件导出验收。

## 本地验证

- JavaScript 合成测试：36/36 通过，直接执行生产扫描脚本；不等于真实 Chromium 验收。
- 首次针对性 JUnit：56 项、55 通过、1 失败。失败是测试使用相同待处理请求键重复登记两个 Referer，与已有去重规则冲突；已修正夹具的上下文身份，生产去重保持。初次日志和 XML 保留在 targeted-tests.log / targeted-first-junit。
- 首次完整构建在独立复查发现“PAGE 打开后主 GET 将 HTML 预览重建为伪音频”时主动停止；只终止核实属于本次构建的 Gradle 进程，不交付其中工件。记录在 build-first-stop.json，原 verified 目录保留，最终交付以 verified-final 为准。
- 最终针对性 JUnit：66/66 通过，覆盖 PAGE→主 GET→预览不变音频、真实媒体元素确认、未插入 DOM 的音频请求、中文来源和早到请求迁移。报告在 targeted-final-result.json；完整构建另含下面的全套测试。
- 最终 benchmark JUnit：486 项，失败 0、错误 0、跳过 0。
- 最终 debug JUnit：486 项，失败 0、错误 0、跳过 0。
- 最终 benchmark Lint：0 错误、0 警告。
- 最终 debug Lint：0 错误、0 警告。

构建前后输入指纹一致：`cfe6e62dba17d762182d906c061382dc064d5a81db9ec122db140391d4b992ae`。

## APK 与安装

- benchmark：`OmniFlow-Browser-0.5.5-dev-17-benchmark.apk`，465310 字节，SHA-256 `8031b4b59e4402ae9346b4ae0e0062e27262094502c14f3cb06b046f40d25ec9`。
- debug：`OmniFlow-Browser-0.5.5-dev-17-debug.apk`，2524941 字节，SHA-256 `2ed8e0d964f28068ccbd285ab7baeb03a5e428231ce83653a65a54fe6fa93ac9`。

安装状态：用户选择手动安装测试；已交付本地 APK，本轮未通过 USB 安装，未清除应用数据。

## 尚未验证的范围

实际排行榜的打开、播放、完整缓存及保存仍需用户在手机复测。本轮没有操作该网页播放器。无 Referer 且早于路由更新的请求、捕获旧导航代次后才完成的 IO 回调，以及无后缀且没有媒体线索的私有接口，仍可能漏检；没有把这些边界宣称已解决。

没有推送、PR、合并 main、发布 Release 或运行 GitHub Actions。构建和签名仅为本地测试交付；使用原 Android 调试证书，非生产签名。

完整机器证据：`D:/Android/Builds/OmniFlow-browser-ranking-audio-20261117`。
