# MZ0 · Media ZIP 宿主 ABI 与 ARM64 Release 构建基线

**日期**：2026-10-29  
**分支**：feature/media-zip-arm64-foundation-20261029  
**基线**：codex/zip-only-browser-20261029 / 0cfbe9c031bf04cf70874e513bc89897d7c70825

## 本轮真实修改

1. Core 新增 ZipMediaEntrypoint.kt：只定义 Media capability port 与已知的三个 Activity、两个 Service 的类型化创建入口，不依赖 Media3。
2. Media 新增 MediaZipEntry.kt：复用 MediaCapabilityPortAdapter、MediaPlayerActivity、MediaDownloadsActivity、MediaShareActivity、MediaPlaybackService、MediaDownloadService，不新增播放/下载引擎。
3. 同步 source_owners.json 与 PowerShell/Bash 完整 Host 的源码复制列表。独立 Core/Media staging 使用相同唯一源码归属机制。
4. 增加 scripts/build_browser_zip_release.ps1：独立构建 ARM64 Release Core 与 Release Browser AAR，转换 Browser DEX，签署 ZIP，核对同证书及 ABI，输出 release-info.json 与 SHA-256。
5. 增加 tools/verify_zip_release_pair.py 和配套测试：拒绝混入其他 ABI、Debuggable APK、错误版本/入口、签名缺失及证书不匹配。
6. 增加 scripts/build_media_release_candidate.ps1、tools/verify_media_release_aar.py 及测试：在独立 Core+Media profile 上编译 Release AAR，确认 Core/Media 类所有权不混入，仍不输出可安装 ZIP。

## 明确未完成

**Media ZIP 尚不可安装，也不可称已跑通播放/下载。**

- 当前 ZipProbePolicy 和 ZipProbeInstallActivity 仍只允许 z1_probe、browser；未开放 media。ModuleBuildProfile 也不会将 Media ZIP 显示为已安装。类型化 ABI 自检常量不代表 Media3 引擎或设备服务可用。
- 现有 MediaPlaybackService 继承 MediaSessionService、MediaDownloadService 继承 DownloadService，MediaPlayerPanel 使用 PlayerView。浏览器的 ContextWrapper Host 不能代替系统 Media3 服务与资源。必须先完成 Android 可声明组件的宿主方案、生命周期和资源装载实测。
- Browser ZIP 打包器只包含 OkHttp/Okio、一个 classes.dex、16 MiB 签名归档限制，不能直接套用到 Media3。需要单独处理 Media3/Guava 等依赖、AAR 资源、DEX/ZIP 限额与隔离，并维持签名校验。
- Android AppComponentFactory 仅在 API 28+ 存在；项目 minSdk 24。若采用该方案，必须给 API 24–27 一个经验证的交付边界，不能默默声明所有设备均可安装。
- 当前工作环境无 Flutter SDK、Android SDK 和连接设备；本轮 Release Flutter/Gradle、APK 签名与真机 Media ZIP **NOT RUN**。已有 Browser Debug ZIP 验收不能延伸到 Release。

## Windows ARM64 Release 验证入口

开发者在 Windows 本机设置四个**环境变量**，绝不能提交证书、密码或将秘密写进日志：

- OMNIFLOW_RELEASE_KEYSTORE
- OMNIFLOW_RELEASE_KEY_ALIAS
- OMNIFLOW_RELEASE_STORE_PASSWORD
- OMNIFLOW_RELEASE_KEY_PASSWORD

随后执行：

    python -m unittest discover -s tools -p 'test_verify_zip_release_pair.py' -v
    python -m unittest discover -s tools -p 'test_media_zip_host_boundary.py' -v
    python -m unittest discover -s tools -p 'test_verify_media_release_aar.py' -v
    powershell -ExecutionPolicy Bypass -File .\scripts\build_browser_zip_release.ps1 -Output D:\Android\Builds\OmniFlow-arm64-release-mz0 -D8Jar <AGP-builder-jar> -RunTests

媒体独立构建（此步骤只生成 Release AAR，不会生成或安装 ZIP）：

    powershell -ExecutionPolicy Bypass -File .\scripts\build_media_release_candidate.ps1 -Output D:\Android\Builds\OmniFlow-media-aar-mz0 -RunTests

脚本对正式签名材料采取 fail-closed：拒绝缺失变量、无效 keystore、名为 debug.keystore 的密钥；Release APK 必须只含 ARM64 Flutter AOT 库，实际包名为 dev.omniflow.omniflow 且不可调试。签名证书不匹配时拒绝交付。

**注意**：更换签名证书不能在手机上直接覆盖安装此前以 Debug 证书签名的 Core。升级前必须明确处理安装身份与用户数据，不能声称原地覆盖。

## 下一轮 MZ1 开发顺序

1. 确定并实现媒体三个 Activity、两个 Service 的真实 Android 固定宿主；优先保持既有 Media3 控制器与 DownloadIndex，不重新开发播放器。
2. 在 Core-only 中验证 Media3 资源、SessionToken、前台下载通知、权限与关闭/重启行为；验证旧 Android API 支持范围。
3. 实现专属 Media ZIP DEX/依赖/资源打包；先实际编译，再增加 allowlist 安装入口。
4. 使用签名 Core + Media ZIP 在设备上测试媒体播放、后台下载、缓存复用、安装更新和回退；在有证据之前不向模块中心标记为可用。
5. 最后让 Browser 通过 Core MediaCapabilityRouter 调用 Media 的四个能力，外部 App 仍由用户明确选择。

本轮没有触发 GitHub Actions，不修改 main，拒绝以源码编译或 JVM stub 模拟替代真机证据。
