# OmniFlow Browser

独立 Android 浏览器，应用 ID `dev.omniflow.browser`，版本 `0.4.1-dev` / `8`，minSdk 24、targetSdk 36。只编译本目录的源码，浏览功能不需要安装 Core、Search 或 Media；请配套 Media `0.4.1-dev` 使用直接试播及播放页修复。内部 Kotlin 包沿用 `dev.omniflow.omniflow`，不代表运行时依赖旧应用。

独立工程保留原生 WebView 浏览器的标签页、书签、历史、阅读、广告过滤与用户脚本，并提供独立入口、网站权限、文件选择、媒体有限验证和独立 Media 发送端。没有引入 Flutter、Media3、ZIP 宿主或后台 HTTP 代理。

产品行为、界面入口、手势、网站与脚本管理、媒体交接、数据清理及后续缺口见[完整功能设计](../../docs/BROWSER_FUNCTIONAL_DESIGN.md)。文档区分当前实现与尚未实现的建议，并逐项对照原 BR 功能台账。

历史功能、验证与 APK 交付记录见[0.3.0 媒体核验与合并交付报告](../../docs/BROWSER_MEDIA_DISCOVERY_20261110.md)、[0.3.1 动态媒体修正报告](../../docs/BROWSER_BLOB_DISCOVERY_20261110.md)与[0.2.0 完善与构建报告](../../docs/BROWSER_PRODUCT_COMPLETION_20261110.md)；`docs/BROWSER_BAR_GESTURES_LINT_20261109.md` 和 `docs/BROWSER_LOCAL_BUILD_20261109.md` 保留更早的 Windows 构建证据。原始源码交接见 `docs/dev_handoffs/Browser_Standalone_V1_20261109.md`。旧版本通过数和 APK 不作为 `0.4.0-dev` 的验证结果。**安装、WebView 真机、性能和真实双 APK 联调仍需设备验收。**

## 0.4.1 播放反馈与链接复制

- “复制播放链接”点击即复制合法 HTTP(S) 完整地址，保留查询和签名参数，不等待核验或要求资源可下载；只复制 URL，仍复核当前标签和文档，blob 明确不能作为独立链接。Android 12 及以前显示复制 Toast。
- “边下边播”和保存被核验中、下载条件或待回执状态阻断时，显示明确弹窗和仅试播、核验下载能力或查看任务入口，不再只依赖顶部状态文字。
- Media 已接受保存任务但无法打开播放器时，按真实回执显示已有任务及查看入口，不将任务当成失败重新提交。
- 配套 Media 修复主线程关闭 TLS 连接导致的闪退。此次修复、构建与设备证据见[交付报告](../../docs/BROWSER_MEDIA_HOTFIX_20261110.md)；历史版本的通过数不替代新版本验证。

## 保留的 0.4.0 直接试播与独立下载检查

- 媒体详情提供“直接试播 · Media”，不等待自动核验完成。发送前停止核验并重查当前标签、文档代次和资源状态；已确认的保护、非媒体、仅网页内部地址与分片不能进入独立试播。
- 当前资源始终排第一，备用资源由用户逐项勾选，总数最多 5 个；不自动把同页视频视为同一内容。配套 Media 只在尚未成功播放时，遇到错误、空资源或 12 秒准备超时切换到下一候选；成功播放后的中断、暂停和结束不会自动跳到其他视频。
- V2 试播向同签名 Media 临时发送所选资源的必要 UA、符合来源页约束的 Referer/Origin，以及点击试播时从 WebView 为精确 HTTPS 资源 URL 读取的 Cookie。上下文限定资源 origin，跨 origin 跳转或子资源不继承；不发送 Authorization，不写入任务库、历史或 Activity 保存状态，也不交给外部播放器或剪贴板。
- MediaKeys 证据只作用于对应地址；明确清单引用才传播到关联组，不再把同页所有 HTTP 资源标为受保护。普通 identity AES-128 HLS 标为“标准加密 · 可尝试播放”，当前不支持下载或合并；SAMPLE-AES、未接入的 KEYFORMAT、EME 和 ContentProtection 显示具体限制。
- 无后缀地址若已有媒体 Accept/DOM 证据，保留其媒体类型。只有先前观察到的疑似媒体 GET 在有限核验返回需要上下文时，才补为“待识别媒体”候选供尝试，不伪造 MIME 或已验证状态；任意网页 403 不会自动变成视频。
- 下载与边下边播继续走 V1 严格核验，不附 Cookie；试播成功不授予保存或合并能力。DASH、直播或超出 Browser 保存核验范围的媒体可尝试播放，实际支持由播放器决定。

## 保留的 0.3.1 动态媒体发现

- `blob:` 显示为“网页内部播放地址”，不再暗示整个视频只能在网页播放；专用详情提供检查页面、继续检测 20 秒、查看本页可试播资源。需要解密或授权上下文的条目显示具体依据。
- 媒体元素之外，有限读取当前页及同源 iframe 的资源加载记录，补充有完整媒体后缀的 HTTP(S) 地址；不猜测无后缀 API，不收集分片、密钥或伪装图片。ResourceTiming 不包含方法或原始请求头，补充核验是有限 GET 尝试，不是原请求重放；已观察的非 GET 请求禁止此补充。
- 自动核验开启时，首次发现 blob 后最多检测 20 秒/10 次；手动可再启动一个窗口。仅前台当前标签运行，导航、切标签、退后台或关闭检测立即停止，不改变持续动态辅助设置，也不增加每页 12 次自动核验预算。
- 可交接的已核验资源优先展示；同页 HTTP 资源与 blob 不自动配对，不把同页不同视频合并。已有 HLS 清单归组和配套 Media 合并导出能力保留。
- DOM 检查增加 5 秒超时，退后台/切标签作废待处理回调；实际 JS 的本地 Node 夹具验证有界扫描与保护状态优先，不替代真机 WebView 验收。详见[动态媒体修正报告](../../docs/BROWSER_BLOB_DISCOVERY_20261110.md)。

## 保留的 0.3.0 媒体自动核验与归组

- 前台自动有限核验已发现的媒体，默认开启、设置可关闭；每页最多 12 个候选、并发 2，不自动下载视频分片。切页、切标签、退后台和关闭检测会取消请求，失败可手动重试。
- 列表实时展示媒体名称、清单或 DOM 提供的清晰度、独立音轨、可确定的时长/分片数量与核验状态，缺失信息明确显示未知。
- HLS 同一主清单的版本与音轨归为一项，交接保留完整主清单以便 Media 选择音视频轨道。保护状态传播到整组，子项不能绕过主清单状态。
- 选择保存后由 Media 下载；支持的完整离线缓存可在配套 Media 中合并导出。Browser 不引入下载器或封装引擎；DASH 不通过当前下载核验，但可经 V2 交给 Media 试播。

## 保留的 0.2.0 功能完善

- 菜单统一为“阅读模式”“下载”“设置”。下载区分普通文件系统管理器与 Media 媒体任务，站点清理和脚本授权范围明确说明。
- 内置原生首页显示最多 12 个固定收藏及可关闭的 6 条最近访问，仍使用底部唯一搜索输入。首页无远程内容请求。
- 统一设置保存首页、默认搜索引擎、会话恢复、近期显示、历史记录和主题，集中访问手势、站点、订阅、脚本及下载管理；主题切换不重建已有网页。
- 正常退出后冷启动恢复最多 8 个标签和当前索引，后台标签按需加载；异常会话先询问，渲染器异常经过旋转仍暂停自动重载。会话不恢复表单、滚动或完整导航栈；关闭最后标签或关闭会话恢复会清除已保存会话。
- 收藏兼容旧记录，新增搜索、编辑、文件夹筛选与改名、上下排序、删除确认、固定到首页；文件夹按收藏分组，删除文件夹将条目移回未分类。
- 外部分享文字先预填；非法地址保留可编辑反馈；满 8 标签可选择替换当前页。损坏会话和收藏保留原数据，超限或无效编辑不会覆盖旧记录。

## 保留的 0.1.2 优化

- 主页右侧菜单按钮并入底部搜索框，保留 48 dp 点击区域。搜索框内右滑后退、左滑前进、上滑展开全部操作；点按文字进入搜索，编辑文字时保留系统选字手势。
- 拖动超过系统触摸阈值即取消原控件点击，快捷功能只触发一次；短拖、多指与取消不误点。网页内缘手势仍单独设置，搜索框快捷操作不依赖网页 DOM。
- 清理剩余 Lint：动态文案使用资源占位符，单例只持有 Application，补齐 Android 12+ 备份排除规则并正确标注 API 要求。程序构造视图、浏览器 JavaScript、ARM64 约定与受 SDK 限制的依赖使用有说明的局部例外，不使用全局关闭或 baseline。
- 更新 WebKit 1.18.0、OkHttp/MockWebServer 5.4.0、测试 JSON 20260814 与 Robolectric 4.17；OkHttp 5.5.x 要求 compileSdk 37，本工程继续使用 compileSdk 36。

- 全部操作菜单的标题固定，操作区按可用高度滚动；横屏、分屏和键盘弹出时仍能访问底部功能。
- 推荐过滤订阅列表与下载确认说明分开呈现，避免 Android 弹窗说明遮住选项。
- 网页渲染器退出后，选择历史条目可按用户指令重建页面；新增 Android 生命周期与真实布局回归。
- benchmark 启用 R8 代码/资源联合裁剪；HTTP 测试改用 Android 单测可编译的测试服务器，保留真实网络取消和预算断言。
- 工具栏保留菜单按钮，导航状态、标签数和媒体数量按变化更新；相同标题不重复调用任务描述接口。
- DOM 检查每个文档只保留一次待处理任务，重复手动点击合并到该结果；导航会作废旧回调。普通页面中不可能触发浏览手势的触摸不额外读取 DOM。
- Android 8.0+ 网页渲染进程退出后清理对应 WebView，恢复工具栏，用户刷新时重建；不自动循环加载崩溃页面。该恢复路径尚未设备验证。
- 历史/收藏按与读取一致的 JSON 预算写入，复用未变化记录的解析结果；超限收藏拒写并保留原记录。
- 广告订阅内容相同时不重新编译/重写缓存，不因无变化检查重载页面；跨订阅 CSS 例外先合并再应用上限。
- 媒体观察复用 URL 解析和候选 ID，未尝试线索优先验证。普通核验保持最小无凭据请求头；V2 的临时播放上下文见上文独立约束。
- 已核对 Media 提交 `28951cba6460e4336f92ef575e6caaf732618069` 的 V1 接收端；未知/处理中回执保留原请求编号，避免误判拒绝后重复新建任务。

## Windows 构建

需要 JDK 17、Android SDK API 36/build-tools、Gradle 8.13。构建只允许在 Windows 执行，脚本会在其他系统上直接停止。不会调用 GitHub Actions、安装应用或清除设备数据。

```powershell
powershell -NoProfile -File .\apps\browser\tools\build_browser.ps1 -Gradle gradle.bat
```

默认运行 benchmark 单测、lint、优化 APK 构建和签名检查。需要额外的 Debug 诊断包时：

```powershell
powershell -NoProfile -File .\apps\browser\tools\build_browser.ps1 -Gradle gradle.bat -IncludeDebug
```

benchmark 使用本机 Android debug keystore，**不是正式生产签名**。可用 `-Gradle` 指定 `gradle.bat` 完整路径，用 `-AndroidSdk` 指定 SDK。该工程没有纳入现有自动构建。脚本成功后会输出真实 APK 路径、应用身份、版本、文件大小、SHA-256、v2 签名和证书 SHA-256；本次源码提交不包含 APK。

脚本同时归档每个变体的 JUnit XML、Lint XML、命令日志以及构建前后的源码指纹；Lint 只接受零错误、零警告，JUnit 不接受失败或跳过。`-MaxWorkers` 默认 1；依赖缓存齐备后可传 `-Offline`。可选 `-RobolectricSdkDir` 指定本地 Android 测试运行库目录，不降低实际 Android API 模拟版本。

`ndk.abiFilters` 仅允许 `arm64-v8a`。当前浏览器代码本身为 Kotlin/Java，系统提供 WebView；如果最终 APK 没有原生库，脚本会如实记录，不把它说成存在 ARM64 原生二进制。

## 媒体发现与交接

默认开启被动请求观察。点击“媒体嗅探”会检查当前页面的媒体元素与有限资源加载记录；“媒体检测”设置中可关闭检测，或明确启用每 2 秒一次的持续前台辅助。首次发现 blob 时的短时自动补扫独立限于 20 秒。没有高权限 JS 原生桥，没有替换网站 fetch/XHR，没有自动验证全部网页流量。

自动有限核验每页最多 12 条，用户也可选择手动核验；最多并发 2 条、每批 12 条，每条有 8 秒总预算、最多 6 次 HTTP 交换、3 次 GET 跳转和 32 KiB 应用采样限制。HEAD 失败会按预算继续有限 GET。达到样本上限会取消请求，避免关闭响应时继续排空整个文件；网络栈可能有少量预读。

DNS 等待使用剩余总预算与 2.5 秒中较小者；系统解析即使不响应中断，也最多占两个 daemon 工作线程，没有排队或持续扩容。正在重新验证时保存仍受核验约束；复制播放链接独立于核验，点击即复制当前文档中的合法 HTTP(S) 地址。直接试播会停止核验并重新检查候选，外部试播也检查最新代次和资源状态。

- MP4、可识别 MIME/文件头的无扩展地址：可直接试播，保存前另行有限核验。
- HLS：区分主清单与媒体清单，展开不同清晰度，保留完整查询参数，解析相对路径并抑制分片。
- DASH：识别 MPD，可交给 Media 试播；Browser 未实现下载分段重建。
- blob/MSE：blob 本身保持网页内资源状态，独立观察到的 HTTP(S) 候选可单独试播；不自动认定它们对应同一个视频。
- 普通 identity AES-128 HLS：允许试播，禁止当前下载/合并。EME、ContentProtection、未接入的加密方式或密钥格式：显示具体证据，仅限制对应地址或明确关联组。有限样本不能证明文件后部没有保护信息。

Media action / 目标包 / extra 沿用既有入口；下载、边下边播和媒体库使用 V1，直接试播使用 V2。V1 资料见 `contract-fixtures/README.md`。`accepted` 只表示接收请求，不表示播放或下载成功。无回执不自动重发；下载请求保留等待 ID，临时试播收到返回后清除等待 ID。Browser 不拥有 Media 播放服务或下载任务，也不向 Media 暴露数据库、CookieStore 或目录。

V1 只传最小 UA 与 HTTPS 来源 origin Referer，不带 Cookie/Authorization。V2 仅为用户所选试播临时提供受限上下文；外部播放器仍只接收 URL/MIME。用户选择“复制播放链接”时原样保留查询参数、顺序及签名，不要求先通过播放或下载核验，也不额外附带任何请求头。需要登录或有保护信息的合法 HTTP(S) 地址也可复制，复制不代表可独立播放；blob 等内部地址不作为外部播放链接。临时链接可能过期，Android 13 起将此剪贴板项标为敏感以隐藏系统预览，仍可正常粘贴。

## 本地验证

HTTP 测试页面与真实合成 MP4/HLS/DASH 样本见 `tools/README.md`。无凭据核验遇到登录上下文应显示相应状态；V2 试播另行检查临时上下文、origin 边界和候选切换，不把核验失败等同于不能试播，也不把接收请求等同于播放成功。

生产模式不主动验证私网地址；Debug 仅在用户确认后为当前精确 loopback origin 开放本机测试。通过 `adb reverse` 使用本机服务时，验证请用单独标注的 Debug 诊断包。benchmark 可浏览该测试页并比较检测开关的开销，但不能把它对私网验证的拒绝记为公网媒体兼容性失败。

纯 JVM 验证不调用 Android Gradle：

```text
python apps/browser/tools/verify_jvm.py --toolchain <JVM_JAR目录> --output <结果目录>
```

该命令执行生产纯 Kotlin 编译/JUnit、全部 Kotlin 文件语法解析以及真实 HTTP 夹具检查，保存命令、输出和源码/配置/夹具 SHA-256。语法解析不解析 Android 符号，也不代替 Android 类型检查、lint、R8 或安装。首轮结果保留在 `validation/20261109-jvm-http.json`，本轮优化结果见 `validation/20261109-optimization-jvm-http.json`。

两端生产 codec 的 JVM 互操作检查见 `contract-fixtures/check_media_codec_interop.py`；它从指定 Media Git 提交只读提取源码，不修改 Media，不作为 Browser Android 应用的依赖。真实 Android IPC 和下载仍需单独联调。

所需 Maven JAR：Kotlin compiler-embeddable/stdlib/script-runtime/daemon-embeddable 2.3.0、kotlin-reflect 1.6.10、kotlinx-coroutines-core-jvm 1.8.0、annotations 13.0、JUnit 4.13.2、hamcrest-core 1.3、org.json 20260814、okhttp-jvm / MockWebServer / mockwebserver3 5.4.0、okio-jvm 3.17.0。Windows 常规构建会由 Gradle 解析自己的构建与测试依赖，不要求手工使用这套 JVM 检查目录。Android UI / Robolectric 测试由 Gradle 执行；纯 JVM 脚本会在报告中列出这些平台测试，不把它们计入纯 JVM 通过数。

## 网站与用户脚本

摄像头、麦克风和大致位置按当前顶层 HTTPS origin 询问，并检查系统运行时权限。其他 WebView 资源默认拒绝。站点权限可撤销；单站 WebStorage/权限清除与所有站点 Cookie/存储/缓存清除分别说明，使用本应用私有数据区。

脚本支持 `@match` / `@exclude` / `@run-at` 的既有有限语法，以及显式声明的 `GM_addStyle` / `GM_info`。新建、复制脚本默认不启用，导入安装会明确提示“安装并启用”。支持本地导入，以及经获取确认、校验预览和安装确认的 HTTPS `.user.js` 远程安装；没有自动更新。`document-start` 使用 WebKit 支持能力和精确 host；不满足条件时明确回退页面完成阶段。`document-idle` 在页面完成后延迟执行。只在 HTTPS 顶层页面运行，不支持任意扩展、跨域 GM 请求、`@require` 或高权限原生桥。

SAF 脚本导入导出在有界后台执行器进行，文档提供器延迟不阻塞 UI；Activity 关闭后不显示过期回执。标签标题最多保存 300 字，超过 16,384 字符的 URL 不恢复，避免截断签名查询或过大的 Activity 状态。
