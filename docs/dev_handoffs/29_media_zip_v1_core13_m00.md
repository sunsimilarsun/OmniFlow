# MZ1 · Media ZIP v1（Core 13 固定基线）交接与 M00 资源阻塞

日期：2026-10-29  
Media 开发分支：`feature/media-zip-v1-20261029`  
Core 源码基线：`8a1781ce74066f1f2d061462d41196d21b39eaa6`（Core 0.3.4+13）

## 实施范围与当前结论

本分支已实现独立 Media ZIP **候选构建器和签名静态核验**，继续复用原有 Media3 引擎、`MediaCapabilityPortAdapter`、`ZipMediaEntrypoint`、`MediaZipEntry`、Media3 `DownloadManager` 与持久 `DownloadIndex`，**没有**另建下载引擎。本分支不能宣称已经交付可在 Core 13 安装的 Media ZIP。

- `native/android/MediaZipEntry.kt` 的 `hostReady()` 不再恒为 false；安装前检验 API28+、Core ComponentFactory、固定七组件的确切类型/包内可见性、Manifest 的 exported/BIND_JOB_SERVICE/FGS 属性、权限声明、Media3/Guava 子 ClassLoader 以及 Android 实际资源与模块编译期 R.id 是否一致。不检查通过就返回 false；没有偷偷将 Android 24–27 标为支持。
- `tools/package_media_zip.py` 使用已有 Release AAR，合并所需 Media3/Guava 等已解析运行时 JAR，通过 D8 `--min-api 28` 生成一个 `classes.dex`，复用 `zip_probe_bundle.build` 的 Core ZIP 清单格式。Core 接口和 Flutter 实现不会被打包进 Media。多 DEX、类重叠、缺依赖、超限全部失败关闭，不改 Core 的大小和条目上限。
- `scripts/build_media_zip_release_candidate.ps1` 复用 `build_media_release_candidate.ps1`，对固定 Core 13 Git 祖先和不变的 Core 自有源、用户明确指定的 Core APK SHA-256 做检查；独立 AAR 编译后导出依赖、打 DEX、签名，再与 Core APK 校验同证书和跨 ClassLoader ABI。密钥只来自环境变量；不会触发 GitHub Actions、修改 main 或自动安装。
- `tools/verify_media_zip_release_pair.py` 检查实际 APK/ZIP 版本、ARM64、签名、清单/条目和 DEX 内容，并报告 Core 资源名称是否出现。静态检查**不等于** Android `Resources` 加载、服务创建、通知授权、前台播放、安装或设备通过。
- 新增 Python、Kotlin JVM stub 的安全门禁测试源码。是否运行见当前分支交付记录；不得以 fixture 或 mock 代替 Gradle/Android/真实服务结果。

### 已有功能，未复制重做

| 业务 | 原有实现 | 本轮处置 |
| --- | --- | --- |
| `media.play` | `MediaCapabilityPortAdapter` → `MediaPlayerActivity` → `MediaController`/原 `MediaPlaybackService` | 保留，需 ZIP 真机确认 SessionToken、后台播放和 PiP |
| `media.download` | 持久 mutation journal → 原 `MediaOfflineDownloads` / `DownloadService` | 保留，需验证重复提交与中断后状态恢复 |
| `media.library` | 原 `MediaDownloadsActivity` / Index | 保留；按 ID 精准聚焦依旧待做 |
| `media.saved_candidates` | 原 DownloadIndex + exact URL / possible-location 分离 | 保留；不同签名 query 不得自动视为相同 |

已完成资源再次播放保持严格离线，`CacheDataSource` 的 upstream 在 cache-only 模式为 null。HLS 分片和安全请求头沿用原实现；是否在动态 ZIP 设备运行尚未检验。

## M00 必须处理的已证实资源阻塞

当前固定 Core 13 生成器 `tools/stage_core_profile.py` 的 `CORE_RESOURCES` **只包含三份 Core 自有文件**（无 Media3 布局、属性、drawable、style、string），不包含 Media3 `ui` / `session` 等 AAR 资源。Core 13 的 ZIP 归档白名单只容许单 `classes.dex`、`module.json`、有限 `assets/*` 和签名元数据，**不接受** `resources.arsc` / 模块 Android 资源表；Core 13 `DexClassLoader` 不会把 ZIP 的 AAR 资源加载进 Android `Resources`。单纯向 ZIP 添加 class 文件、XML asset 或包名相同的 R 类无法修复此问题。

请 M00 选择并实证以下一条不破坏 Core 13 签名和可选模块边界的路径：

1. 在 Core 固定资源宿主中预编译足够的 Media3 UI/Session/通知资源和稳定 R ID 映射，**不引入 Media3 业务/引擎字节码**；重新构建并验证 Core APK 版本、体积、DEX R8 ABI 与 Browser ZIP 兼容。由于 APK 内容变化，须明确新的 Core 源码/二进制基线与签名配对，不得沿用旧 APK SHA 称为同一构建。
2. 或在 M00 定义经实际运行验证、Android API28+ 支持的受信任模块资源加载和类/资源 ID 协调 ABI，再允许 Media 使用。必须同时具备资源隔离、签名校验、安装/更新/回退和设备验证；不得仅加载裸 `assets/*`。

已知 Media `hostReady` 代码会核对 `androidx.media3.ui.R$layout.exo_player_view`、`exo_player_control_view` 和 `androidx.media3.session.R$drawable.media3_notification_small_icon` 的非零编译 ID 是否等于实际 `Resources` ID；这三个**是最小预检项，不是完整运行时资源清单**。完整清单必须从 Media3 1.9.4 解析的实际 AAR 包、合并资源和 `aapt dump resources` 中产生，并检查其他 Media3 依赖资源及主题/通知。当前未取得 AAR/APK 构建工件，不能给出可信的体积增量、资源总数或运行数据。因此**没有请求放宽** Core 32 MiB 归档/64 MiB 解压/单资源 4 MiB/128 条目边界；只有测出超限后才附实测字节数据提交限额变更。

M00 同时需要核对 `AppComponentFactory` 扩展 Media3 `DownloadService` / `MediaSessionService` / PlatformScheduler 是否有实际 ART 类加载、`onCreate`、通知和调度约束，包含 `GET`/FGS 新权限限制，不能仅凭 `hostReady` 自检视为系统组件可用。API24–27 对特殊系统组件始终拒绝。

## Windows 验证（需已安装 SDK/JDK/Flutter，且用户提供签名）

已知 Core 13 测试 APK 的来源交接哈希：`5737c8b3bf24636e4aafdbd82be63733e06bc032c04cb9fc1fa6b96dd7b81f8e`。**它是以前的本地 Core 测试产物，不代表本环境有该文件。** 若用另一个重新构建的 Core APK，必须使用自己实测的 SHA-256 并确保其来自固定源码基线。

```powershell
# 需从本 Media 分支 checkout；不运行 GitHub Actions。
$env:OMNIFLOW_RELEASE_KEYSTORE = '<本机同 Core 的密钥文件>'
$env:OMNIFLOW_RELEASE_KEY_ALIAS = '<alias>'
$env:OMNIFLOW_RELEASE_STORE_PASSWORD = '<仅本进程使用>'
$env:OMNIFLOW_RELEASE_KEY_PASSWORD = '<仅本进程使用>'

python -m unittest discover -s tools -p 'test_media_zip_host_boundary.py' -v
python -m unittest discover -s tools -p 'test_package_media_zip.py' -v
python -m unittest discover -s tools -p 'test_verify_media_zip_release_pair.py' -v

powershell -ExecutionPolicy Bypass -File .\scripts\build_media_zip_release_candidate.ps1 `
  -Output 'D:\Android\Builds\OmniFlow-media-zip-mz1' `
  -CoreApk 'D:\Android\Builds\Core13\artifacts\OmniFlow-Core-0.3.4+13-arm64-test.apk' `
  -ExpectedCoreApkSha256 '5737c8b3bf24636e4aafdbd82be63733e06bc032c04cb9fc1fa6b96dd7b81f8e' `
  -D8Jar '<本机 D8/R8 完整 jar>' -SigningPurpose local-test -RunTests
```

预期生成的 `artifacts/OmniFlow-Media-v1-candidate.zip` 是**签名静态候选**，`media-pair-info.json` 及 `media-binary-info.json` 记录通过/拒绝证据；必要时从这些 JSON 和构建日志计算真实 ZIP 压缩率、DEX/依赖/资源尺寸。即使全通过，仍不得在 M00 资源与服务问题解决前宣布 `hostReady` 通过或者给用户安装。

## MZ2 设备验收清单（尚未运行）

- API 28/29、33/34+ 正确实例化：3 Activities、2 Services、PiP Receiver 与 PlatformScheduler；API24–27 拒绝。
- 同签名 ZIP 安装、重新验证、升级、停用、回退；关闭或删除后不会继续启动新会话；已提交的合法下载任务有清晰停止/恢复语义。
- HTTP MP4/HLS/音频、倍速、横/竖屏、PiP、后台音频和通知媒体控制；离开页面不会释放正在运行的合法 MediaSessionService。
- 同 URL 已完成资源回放严格断网、下载中重复请求不建立第二任务、同路径不同 query 只提示候选；持久化任务重启、失败重试、通知权限被拒绝、网络/存储不足、HLS 分片和范围缓存。
- Core-only 未安装 Browser 时直接用户输入 URL、Android ACTION_SEND 文本分享；Browser 仅通过 Core 能力路由，Media 不直接反向依赖 Browser。
- 禁止把 Kotlin stub、签名静态验证或手机上运行了 Core 的事实替代这些设备测试。

**未经批准：不启动 GitHub Actions，不自动推送合并或改写 Core 公共接口。**
