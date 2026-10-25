# OmniFlow 逐项优化候选与验收门槛（2026-10-25）

> 分支 `fix/quality-pass-20261025`。以 Draft PR #34 的媒体候选为父提交，集成 PR #35 的可选信息卡片/RSS。**未合并 main，不代表 SDK 编译或真机验收成功。**
> 不清理/迁移任何用户下载库或搜索规则；原 Router 单 UI 和指定 App 失败不兜底原则保持不变。

## 本轮变更

| 用户问题 | 已提交的代码 | 完成边界 |
| --- | --- | --- |
| P0 已保存视频再次下载 | 继承 PR #34 中相同完整 URL 的 DownloadIndex 复用、下载队列短时间去重、已完成缓存只读、变化签名 URL 人工选择 | 代码候选；相同包名覆盖升级、HLS/MP4 真机测试未完成 |
| P0 持久下载容量保护 | 继承 PR #34 的 512 MiB 剩余空间阈值、库上限、DownloadService 启动即检查并每秒周期暂停；空间读数异常时保护性停止；恢复下载前复核配额 | 非严格逐字节硬配额，超大段可能超限；未实测 |
| P1 下载列表遗漏与卡顿 | 继承 PR #34 的最新 100 条选取及历史完成任务全索引查询；本轮把 UI 列表索引扫描/容量统计及浏览器已保存版本扫描放到单线程工作线程，记录无变化时不重建行，刷新由 1.8 秒改为 3 秒 | DownloadManager 主线程获取首次可能仍慢；需要 10/100/1000 条真实库测 P50/P90 |
| P1 Router 已显示却不能提交 | 冷启动规则载入期间保存 IME/快捷入口的最后一次提交；载入成功后执行，载入失败给错误；不延迟首帧 | 需真机验证分享文本、ACTION_VIEW、快速连点和输入法 |
| P1 默认浏览器网页链接 | Manifest 注册 VIEW+BROWSABLE+http/https，同时修复老 Android Host 增量迁移，加入 Manifest 幂等和遗留工程升级测试 | Android 默认浏览器角色/应用选择需设备侧测试，不假设系统自动设为默认 |
| P1 后台任务恢复 | Media3 PlatformScheduler + Android JobScheduler service，增加 RECEIVE_BOOT_COMPLETED；用户打开下载管理时显式初始化可继续的下载任务；保持用户暂停/空间暂停 stopReason | Android 12+ getScheduler 可能不会调用；强制停止和前台服务限制不保证自动恢复 |
| P1 本机搜索开销 | 对网址/过长内容提前跳过本机搜索，增加 Kotlin/JUnit 输入分类回归测试，保留 220ms 防抖和后台查询，增加 60 秒应用元数据缓存及 ContentProvider CancellationSignal | 待真机测频繁输入、缓存过期和权限撤销 |
| P2 RSS/信息卡片 | 从 PR #35 复制候选代码、依赖和解析单测；新增响应全程 20s 限时及缓存写入失败检查 | 目前仅 Flutter 设置内可打开、公开 HTTPS 源；未做 Android 编译、无凭据连接器；已对验证过的公网 IP 建立 TLS 连接并禁用代理以避免 DNS 重绑定；仍需真实网络和 Flutter 测试 |
| P2 Android 构建脚本 | 沿用 PR #34 的 UTF-8 BOM/Windows smoke 验证；Windows 验证脚本去掉旧分支硬编码，支持 `-ExpectedBranch`，加入 `flutter doctor -v` | 完整 Android Host 仍为 bootstrap 生成式；构建环境/CI Runner 待修复 |

## 必须执行的验收命令

Windows PowerShell（需 Flutter、JDK17、Android SDK 和 Python）：

```powershell
git fetch origin
git switch fix/quality-pass-20261025
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify_p0_local.ps1 -ExpectedBranch fix/quality-pass-20261025
```

Linux/macOS：

```bash
bash scripts/bootstrap.sh
python3 -m unittest discover -s tools -p 'test_*.py' -v
cd android && ./gradlew :app:testDebugUnitTest --no-daemon && cd ..
flutter analyze --no-fatal-infos
flutter test
flutter build apk --debug
```

## 真机验收门槛（缺一不应合并）

1. 同包名/签名覆盖升级后原规则、历史、DownloadIndex、缓存均在；禁止卸载或清除数据测升级。
2. 同 URL 已完成、下载中、暂停、失败状态重复点「独立播放」「保存并播放」，只在明确授权下新建任务，完成任务严格离线；签名变化只给人工选择。
3. 512 MiB 阈值、可选库上限、并发大资源和 HLS 下载低空间暂停与可恢复；不存在未提示的空间耗尽。
4. 10/100/1000 条下载记录显示最新 100 条，重复刷新无明显 UI 冻结，排序准确。
5. 冷启动首帧/IME/规则加载及 ACTION_VIEW 外部网址接管，目标指定 App 无法打开时显示错误，**绝不自动兜底**。
6. Android 11 与 Android 12+ 验证网络暂断恢复、系统清理后台、通知权限拒绝、用户主动停止、低空间保护；不声称所有系统都可自动恢复。
7. 本机 URL 不触发联系人/日历查询，普通中文名称仍可检索。
8. RSS 2.0、Atom、错误响应、断网、慢速数据源、字段错误、缓存保留；Router 首帧未启动 Flutter/网络请求。
9. GitHub Actions Android Job 有非空 steps，Flutter analyze/test、Kotlin/JVM、Debug APK 均通过。当前 zero-step Runner 失败不能归咎于源码编译。

## GitHub 分支关系

- `main`：仍是上次经过集成的稳定开发主线，不包含本轮功能。
- PR #34：B4.2a/b、视频复用和容量保护的 Draft 修复基础；本分支以其最新确认 SHA 为基线。
- PR #35：RSS/Info Hub 候选文件已复制到本分支，尚未经 Dart/Flutter 完整验证。
- 本分支：集成候选；**暂勿同时把 #26/#27/#28/#34/#35 多次单独合并进 main**。正式合并前应复核文件差异并择一集成来源。

## 2026-10-25 第二轮修复记录

- 对已经由 Flutter bootstrap 生成的 `AndroidManifest.xml` 自动增量注入网页 VIEW filter，无需删除 `android/` 或重新安装。
- RSS/JSON HTTP 客户端只向经公网 IP 校验的地址发起直连（TLS 保留域名验证），补测文档网络地址及本机地址；全部远程加载仍须手动配置。
- 本机搜索缓存应用名称 60 秒，超过阈值的输入不查询联系人/日历，ContentProvider 支持取消过期查询。
- 低空间检测由服务启动后 2.5 秒改为尽快执行，检测周期缩短至 1 秒，读取失败保护性暂停。
- 浏览器完成下载匹配移动至专用 worker，防止已保存条目增多时阻塞网页或候选面板。
- 下载通知现在正确识别“存储检查失败”保护性暂停原因；Android CI 增加本轮专项回归测试入口。
- 修复 InfoCardsPage 里依赖运行时 `kind` 却写成 `const Text` 的明确 Dart 编译错误；补静态回归守卫。
- 修复远程信息卡片连接工厂仅返回普通 TCP Socket、没有做 HTTPS TLS 握手的严重缺陷；现在在已检查公网 IP 上建立 TCP，再用原域名进行 TLS SNI/证书验证，不接受证书错误；使用 HTTP/1.1。
- 修复历史或异常刷新间隔（如 37 分钟）在 `DropdownButtonFormField` 中触发断言的问题；卡片配置已保存而缓存写入失败时同步 UI 并准确提示。
- 卡片链接设定 2048 字符上限，持久显示缓存设定 256 KiB 上限，避免异常 RSS 数据导致本地首选项膨胀。
- Router 加载规则失败后取消遗留 ACTION_VIEW 自动执行；用户已提交搜索但无启用规则时显示可操作错误。
- 用 `powershell -NoProfile -ExecutionPolicy Bypass -File .\\scripts\\doctor_android.ps1` 检查 Android 构建环境；该脚本不会安装组件或更改系统变量。
