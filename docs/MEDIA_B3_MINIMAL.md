# OmniFlow B3.0 / B3.1 · 媒体嗅探与独立播放候选

状态：**PR #17 已合并 main、Debug/Profile 自动化构建通过，仍待真机验收，非正式发布**。参考海阔视界的浏览器嗅探体验和 FongMi 的独立播放理念，未复制二者代码。本阶段只实现“网页 → 媒体候选 → 用户选择 → Media3 播放”，不宣称万能嗅探。

## 架构与实现

- `RouterEntryActivity` 完全不依赖 Media3、WebView 或媒体资源读取；只有进入 `BrowserActivity` 才实例化每个标签页的 `MediaSniffer`，只有点击候选的“独立播放”才创建 `MediaPlayerActivity` 及 ExoPlayer。
- `MediaSniffer.kt`：每标签最多 40 条内存候选；`WebViewClient.shouldInterceptRequest` 只记录**未被过滤拦截**且路径扩展名可确认的 MP4/WebM/MP3/M4A/AAC/OGG/WAV/HLS(`m3u8`)/DASH(`mpd`)；拒绝主文档、ts 分片、文件/JS/blob URL、含账号密码的 URL、超长 URL，线程安全去重。切换网页导航会清空对应标签的候选。
- 用户在 Browser 底部点 **「媒体」**，一次性在当前页面执行受限 DOM 检查：仅读取 `video/audio/source` 的 `currentSrc/src`，转换相对 URL，返回最多 40 个 HTTP(S) 地址，不下载、修改或上传网页内容，也不执行网络获取的脚本。结果与本标签的请求候选去重，选择候选后可以“独立播放”或“复制资源链接”。
- `MediaPlayerActivity.kt`：应用内部显式 Intent、`exported=false`；Media3 1.9.4 的 ExoPlayer + PlayerView，HLS 和 DASH 专用依赖，默认支持媒体控制、拖动、简单倍速、生命周期暂停与释放、播放器错误提示。没有后台播放 Service、PiP、缓存或永久下载。
- Linux/Windows bootstrap 均复制 B3 Kotlin + JVM 测试文件、添加 pin 版本的 Media3 依赖，并通过各自 Manifest 生成逻辑声明仅内部可访问的 PlayerActivity。CI 验证 Router 与媒体播放器隔离、Gradle/JVM 单元测试、Debug/Profile APK 编译。

## 正确性、安全及已知限制

1. **仅识别可观察到的候选，不保证一定可播放**。WebView 的 `shouldInterceptRequest` 看不到 `blob:`，不保证完整观察重定向链、Service Worker、MSE 或 WebSocket。页面使用 MediaSource/MSE、DRM、动态签名 API 的资源可能无法提供独立播放地址。
2. 不读取/转发用户 Cookie、登录令牌、自定义授权头或 Referer；首期优先验证公开的 HTTP(S) 媒体。需要鉴权的站点可能显示明确播放失败；后续须单独设计最小权限的站点授权请求头和域名限制。
3. 无通用站点脚本执行、抓包代理/VPN、DRM 规避、无障碍网页操作或自动下载。离线缓存与边存边播归 B4；规则适配归 B3.2。
4. 仅点击“媒体”时触发一次 DOM 扫描；后续 AJAX 动态加载后可再次点击刷新。异步 JS 回调必须匹配同一个标签和导航页面，防止串页。
5. 候选列表只保存在当前浏览器标签内存，切换或关闭标签不会把它同步到外部服务或磁盘；复制 URL 需用户主动选择。
6. 非标准链接与未标注扩展名的媒体可通过真实 `video/audio/source` 节点进入候选；播放器并不保证能解析这些链接的编码及容器。

## 独立 Profile 测试包

PR CI 通过时，下载 Artifact `OmniFlow-B3-media-profile-apk` 并解压 `app-profile.apk`。测试包名是 `dev.omniflow.omniflow.b3probe`，桌面名称为 **「OmniFlow 媒体测试」**，与现有 OmniFlow、B2.1 订阅测试应用的安装/存储相互隔离；不用于验证主应用的旧数据迁移。首次打开会使用默认搜索规则。Profile 与 Debug 不是正式发行包。

## 操作与验收

从本分支 Actions 的 Debug Artifact 安装 APK（注意不同 Debug 签名可能导致升级失败；**先导出 OmniFlow 规则 JSON，不要为了安装测试包直接清除数据**）。进入设置或搜索规则选择内置浏览器：

1. 打开自建公开测试网页（HTML5 `video` / `audio` / `source`，以及包含 MP4/MP3/HLS/DASH 请求的页），点击「媒体」，候选显示正确格式和来源；选择资源点“独立播放”。
2. 播放器播放、暂停、拖动、调速、回到网页，再次进入应能正常新建/释放播放器。带 HLS 和 MPD 的链接能正确指定 Media3 媒体类型；不可播放时显示错误。
3. 在两个网页标签内访问不同媒体，分别点击「媒体」，不能相互串候选；网页切换后的旧 JS 结果不应混入新页面。
4. 请求 `segment.ts`、广告资源、URL 里仅有 `?format=m3u8` 等不应被误判；超过 40 条也不会持续扩大内存。
5. 对 `file:`、`javascript:`、`blob:`、含用户名密码及无效 URL 必须拒绝播放或记录；Manifest 中播放器不导出，没有独立桌面入口。
6. 旧有 Browser B1/B2.1 功能：前进/后退、标签、下载确认、阅读模式、Adblock 规则订阅和禁用过滤均不发生回归。
7. 检查该模块没有影响 Router 启动界面和设置入口；启动性能正式量测按用户决定后置，但保持原有日志打点和无媒体初始化的静态约束。

**测试建议：** 先用公开、自有或明确授权的无 DRM 测试素材，不以付费 DRM 网站作为功能验收标准。B3.1 通过 CI 只能说明构建与有限边界正确；网站兼容与实机解码仍须实测。

## 后续

- **B3.2**：声明式站点规则、候选质量排序、更多来源归并、已授权请求头、播放器音轨/字幕。
- **B4.0**：Media3 下载索引、SimpleCache/CacheDataSource、HLS VOD 缓存、暂停续传及边存边播；依资源类型区分缓存和持久保留。
- 暂不加入 mpv/FFmpeg/Spider 脚本内核，待失败样本确定必要性再选。
