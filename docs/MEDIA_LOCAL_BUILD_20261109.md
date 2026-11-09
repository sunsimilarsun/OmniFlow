# Media 本地编译与优化记录（2026-11-09）

已在 Windows 实际构建 `dev.omniflow.media` **0.1.1-dev / versionCode 2** 的 Debug 与 Benchmark APK。Benchmark 启用 R8 和资源收缩、不可调试，两个包均使用本机 Android Debug 测试证书。没有执行 GitHub Actions、推送、PR、合并或正式发布。

源码基于 `origin/feature/media-standalone-v1-20261109` 的 `28951cba6460e4336f92ef575e6caaf732618069`，优化位于独立分支 `codex/media-local-optimize-20261109`、工作树 `D:/Documents/git/OmniFlow-media-20261109`。原工作树的 main 与原有未跟踪文件保持原状。最终源码提交和 APK 对应关系记录在交付目录的 `build-info.json`。

## 主要改动

- 下载页按任务 ID 复用行和按钮，稳定进度刷新只更新变化的文字；修复空列表、读取失败后的恢复，清理过期速度采样。
- 播放入口通过同一个 Player 包装层记录播放/暂停意图，修复准备阶段暂停被后续准备结果覆盖的竞态。异步选源完成时重新检查页面可见性：隐藏视频不擅自播放，音频和画中画保留相应行为。
- 缓存续读保留原有实体校验条件。原来依靠 Last-Modified 确认的内容，不能因新响应出现 ETag 就跳过缺失的 Last-Modified，避免拼接不同版本的媒体字节。
- Android 13+ 使用系统返回回调，播放器先退出全屏；交接页返回维持正确的取消/未知结果。保留旧系统返回路径。文件选择器仅在实际授予对应权限时持久化读取权限。
- 修复 Gradle 单测配置、生成源码与 Lint 的任务依赖、Manifest MIME 类型和返回回调配置，更新已弃用的 Media3 错误常量。修复 Windows ffmpeg 分片输出目录。
- 构建脚本按实际 variant 运行单测，核验真实 JUnit 数量与 HTTP 集成用例，不把跳过当作覆盖；保存失败退出码和旧报告。修复 PowerShell XML 属性同名问题以及 aapt 平台版本误识别问题。

## APK 与校验

交付目录：`D:/Android/Builds/OmniFlow-media-20261109`。

| 文件 | 字节数 | SHA-256 |
|---|---:|---|
| `OmniFlow-Media-0.1.1-dev-benchmark.apk` | 1,760,729 | `c560b3ce1e99416eae6a63c46cbd0d6dbf6bd3f4ec1a0158ec9bee59c1a75b43` |
| `OmniFlow-Media-0.1.1-dev-debug.apk` | 6,825,944 | `0a5b49e1855d5ee5ce95cbfecec68cc29cf1a0ad9f2a74ea316d3e896a6e7d16` |

实际 APK 的包名、版本、min SDK 24、target SDK 36、debuggable 状态均经 aapt 检查；apksigner 验证通过，两个包的证书 SHA-256 均为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。这是本地测试签名，不是正式发布签名。APK 无 `.so`，ARM64 ABI 配置不代表额外提供原生解码器。

## 实际验证结果

| 检查 | 结果 |
|---|---|
| Debug Gradle 单测 | 108 项通过；失败、错误、跳过均为 0 |
| Benchmark Gradle 单测 | 108 项通过；失败、错误、跳过均为 0 |
| 两种 variant 的 Android Lint | 各 0 错误、45 警告；没有全局禁用或新增 baseline |
| Python HTTP fixture 自测 | 8 项通过 |
| PowerShell 构建脚本行为回归 | 5 项通过；旧 XML/aapt 解析错误均经回退验证可被测试捕获 |
| 源码边界 | 35 个共享 native 源文件、40 个生产源文件通过边界检查 |
| APK 组装、R8、资源收缩与签名 | 两个包实际构建并核验通过 |

Gradle 运行提供本地 HTTP fixture，真实覆盖 HLS/DASH 下载后禁用上游读取、MP4 提取与离线 seek。新增回归覆盖真实 CacheDataSource 的实体校验、下载行复用、MediaSession 播放暂停、页面退出期间延迟选源、API 24/35 返回处理。它们属于 JVM/Robolectric 验证，不等于真机验证。

85 个构建输入的编译前后指纹一致：`8ea708ed48b20a0d2fd37a852d37cf434c3fe16e13962ef47493db97150eaef7`。另逐字节确认 35 个暂存生成源码与规范源文件相同。原始 `debug/apk-report.json` 和 `benchmark/apk-report.json` 保留编译时的基线提交与 dirty 状态；顶层 `build-info.json` 将最终提交绑定到相同输入指纹，未改写历史构建状态。

交付目录保存 APK、`.sha256`、签名、aapt、JUnit XML、Lint HTML/XML/文本、构建日志及输入指纹。中途暴露的 DSL、依赖访问、Lint、测试夹具与报告解析问题已修复，失败记录保留用于追溯。

## 工具链与未验证项

使用 JDK 17.0.20.101、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.0、Media3 1.9.4、Android SDK 36。本机依赖下载通过已有本地代理完成，代理参数仅作用于构建进程。构建入口与可重复命令见 `apps/media/README.md`。

ADB 未连接设备，因此没有宣称已验证设备解码、首帧/FPS、前台服务、OEM 后台与重启恢复、实际 SAF 导出、Browser 与 Media 双 APK 真机交接。保留的 45 条 Lint 警告主要涉及文本国际化、依赖版本和 View 构造器；未将警告数量说成零。

仍待后续优化：大型 SAF 导出与元信息操作共用执行队列，可能延迟新资源准备；主入口 URL 草稿和等待通知授权的请求尚未跨 Activity 重建保存。本轮没有据此声称设备性能提升百分比。
