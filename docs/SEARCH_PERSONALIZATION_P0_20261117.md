# Search 个性化 P0 交接（2026-11-17）

本轮在 `c2e538a515eb5a29d29cf3b1da82ec5dfd950be6`（0.26.18-dev / 37）上实现用户批准的 13 项 P0，当前版本为 **0.26.19-dev / 38**。工作树是 `D:/Documents/git/OmniFlow-search-personalization-20261117`；最终源码身份从 [build-info.json](D:/Android/Builds/OmniFlow-search-personalization-20261117/build-info.json) 查询，文档不嵌入自身提交 SHA。本轮没有触发 GitHub Actions、push 或 PR。

证据根目录：[OmniFlow-search-personalization-20261117](D:/Android/Builds/OmniFlow-search-personalization-20261117)。逐项源码/测试证据见 [P0-IMPLEMENTATION.md](D:/Android/Builds/OmniFlow-search-personalization-20261117/P0-IMPLEMENTATION.md)，真机图片操作见 [UI-VALIDATION.md](D:/Android/Builds/OmniFlow-search-personalization-20261117/UI-VALIDATION.md)，备份细节见 [BACKUP-VALIDATION-NOTES.md](D:/Android/Builds/OmniFlow-search-personalization-20261117/BACKUP-VALIDATION-NOTES.md)。最终设备恢复、自定义图标 93 样本和交付状态以 [VALIDATION.md](D:/Android/Builds/OmniFlow-search-personalization-20261117/VALIDATION.md) 为准；旧轮次证据不替代最新源码验证。

## 本轮变化

| 项目 | 实现及范围 |
|---|---|
| A01 输入与多来源测量 | 隔离 runner 覆盖替换、追加、退格、组合、提交、改词，并记录来源配置/授权；InputConnection 测量不等同人工真实 IME 全流程验收。 |
| A02 分开计时 | 分开记录可操作首结果、指定目标、首屏真实图标、来源完成；缺失阶段保留为未完成，不用占位图或任意首项冒充目标。 |
| A03 位置与手势稳定 | 同查询保留可见条目和视口偏移；交互期间延后排名重排，撤权/移除仍立即生效。 |
| C01 逐项图标 | 应用、配置规则、创建器/静态保存项和系统快捷入口可单独换图；应用同页编辑别名、置顶、隐藏。 |
| C02 自选图片 | 系统文件选择器、预览、缩放和平移裁剪；后台解码并保存私有 PNG，删除原图后仍可读取。 |
| C03 文字/Emoji | 完整字符串、大小、前景/背景颜色、形状和预览；非法颜色/超限文本阻止保存，不截断 Emoji。 |
| C07 一致显示 | 搜索、管理、编辑、置顶共用目标解析及默认规则；4 个控件保持各自默认 glyph，6 类分类默认无图标。 |
| C08 资产生命周期 | 内容摘要、原子保存、受锁保护的图片/引用提交；保存成功后后台清理，管理页可手动重试清理。 |
| F01 更多操作 | 应用/快捷结果集中提供打开、快捷入口、外观、应用置顶/隐藏及分享名称；普通单击仍执行当前目标。 |
| G01 设置选应用 | 可搜索当前用户全部可见且启用的 launcher 应用；隐藏项可恢复，卸载/停用项保留已有偏好。 |
| H01 完整备份 | 10 个分区与所引用 PNG，包括默认来源、范围、显示、文字/图片图标和三类入口引用。 |
| H02 统一备份入口 | 设置、旧数据入口等转至同一备份页面；逐分区预览、冲突合并、显式确认，旋转不重放导入。 |
| J05 回归与交付核验 | Python、JUnit、Lint、隔离 Android 功能、真实 SAF 图片流程和同口径采样分别留证；最终调度调整后完整本地验证已重跑。 |

首批内存查询仍由后台 executor 执行。最后一处调整将 `scheduleSearch` 中用于提交任务的 `ui.post(task)` 改成 `task.run()`，在当前 UI 回调内提交后台任务，省去一次主线程队列等待；没有把查询或 PM 读取搬到主线程。重来源仍独立延后/合并，旧代际投影与权限检查保留。确定性回归 `inputConnectionEnqueuesWithinItsEventAndSupersededRowsStayInert` 与调整后的两类全套均通过；性能观察仍按下文分别报告，不据此推断所有指标无回退。

## 使用方法

1. 在应用结果点“更多”→“编辑图标与外观”，或长按应用结果进入统一编辑。设置中的“应用别名、置顶与隐藏”可直接搜索应用，包含已隐藏项；无需先在搜索结果找到它。
2. “选择图片”进入系统文件提供方；选图后用放大、水平和垂直滑杆调整方形预览，点击保存才生效。“文字 / Emoji”可设文字、颜色、形状和大小；错误会显示在当前页并阻止保存。取消保留原配置，旋转保留草稿。
3. “恢复默认图标”先改变预览，仍需保存。恢复图标不清除应用别名、置顶或隐藏。若其他页面已修改同一目标，保存会拒绝过期草稿，需重读后再改。
4. 设置→“图片、文字与逐项图标”管理来源、入口、控件与分类；“清理未使用图片”只清理三处图标权威均未引用的私有资产。正常保存后也在后台清理；清理失败不撤销成功保存。
5. 设置→“备份、导入预览与冲突合并”选择导出范围，或读入文件后逐分区预览并确认。应用/快捷结果的更多菜单按对象提供动作；“分享名称”只分享名称和所属应用，不是可执行入口。既有快捷入口单击执行、系统快捷长按管理约定保留。

## 备份与资产边界

- 备份为明文 JSON，可能包含个人参数；历史默认不勾选。新容器 v2，兼容旧 v1 和独立规则 JSON，只识别文件实际存在的分区。完整文件上限 48 MiB，图片总量 32 MiB/256 张，单 PNG 512 KiB，图片导入输入 8 MiB；图标归一化为 256×256。
- 逐分区确认和当前值校验，不是全库原子恢复。“替换冲突项”仍保留备份之外的本机项目。通常先恢复规则再恢复外观；若同 ID 规则改变了当前默认来源，需先显式选一个不受影响的默认来源，再继续恢复。
- 不导入系统权限、URI 授权、系统固定回执、外部应用或图标包本体。创建器、静态、系统入口均须本机复验；静态指纹包含安装更新时间，跨机/重装可能拒绝整个分区并要求重新添加。恢复引用不执行外部目标。
- 图片缺失、篡改、非法引用或过期预览会拒绝写入；图标引用和资产提交避免与清理交错。没有断电/磁盘故障真机验收，也不承诺跨分区失败时回滚所有已经确认的分区。
- 默认静态/创建器入口仍可能使用父应用图标；图标包可视选择器、全部入口原生图标准确性及跨资料搜索属于后续范围。

## 本地复现

以下为当前 Windows 主机路径，其他机器须替换工具与缓存位置。命令仅说明如何重跑，本文件编写期间未执行 Gradle 或操作手机；构建/采样应由单一执行者串行协调。

仓库根目录执行 Python：

```powershell
$env:PYTHONUTF8 = '1'
& 'C:/Users/sun/AppData/Local/Python/pythoncore-3.14-64/python.exe' -m unittest discover -s tools -p 'test_search*.py'
& 'C:/Users/sun/AppData/Local/Python/pythoncore-3.14-64/python.exe' -m unittest discover -s tools -p 'test_measure_search_first_results.py'
```

本地完整 Android 检查需要 JDK 17、SDK 36、Gradle 8.13 和已缓存的 Robolectric 运行库；不触发远端工作流：

```powershell
$env:JAVA_HOME = 'D:/Android/Java/jdk-17.0.20.1+1'
$env:ANDROID_SDK_ROOT = 'D:/Android/Sdk'
$env:GRADLE_USER_HOME = 'D:/Android/GradleCache'
$searchGradle = 'D:/Android/GradleCache/wrapper/dists/gradle-8.13-bin/5xuhj0ry160q40clulazy9h7d/gradle-8.13/bin/gradle.bat'
& $searchGradle -p apps/search :app:testDebugUnitTest :app:testBenchmarkUnitTest :app:lintDebug :app:lintBenchmark :app:assembleDebug :app:assembleBenchmark --offline --no-daemon --max-workers=1 '-PsearchRobolectricSdkDir=D:/Android/User/robolectric'
```

普通 APK 不包含 runner。隔离采样包使用同一命令入口加 `-PsearchPerf=true` 构建 `:app:assembleBenchmark`，包名为 `dev.omniflow.search.perftest`。普通交付构建须去掉此开关，并核对 APK 元数据。

设备采样脚本留在证据根目录：[run-device-samples.py](D:/Android/Builds/OmniFlow-search-personalization-20261117/run-device-samples.py)、[run-paired.py](D:/Android/Builds/OmniFlow-search-personalization-20261117/run-paired.py)。前者核对已安装隔离 APK 哈希，不安装或清除数据；后者会交替安装两个同签名隔离 APK，并按输入模式交替先后顺序。`run-paired.py` 当前含本次设备序列号及两 APK 路径，复跑前应核对目标和哈希，不用于日用包。已有输出使用新 tag/目录，避免混入旧样本。

```powershell
# 仅在目标隔离包已安装、设备已解锁且采样由主任务协调时运行；替换 SERIAL/APK/OUT。
python D:/Android/Builds/OmniFlow-search-personalization-20261117/run-device-samples.py --serial SERIAL --apk APK --out OUT --sources apps --iterations 15 --modes replace,append,backspace,compose,commit,correct --foreground-launch
python D:/Android/Builds/OmniFlow-search-personalization-20261117/run-paired.py --sources apps --iterations 15 --tag NEW_UNIQUE_TAG
python tools/measure_search_first_results.py --input CANDIDATE_JSON --baseline BASELINE_JSON --out COMPARISON_JSON --candidate-ref CANDIDATE_SHA --baseline-ref c2e538a515eb5a29d29cf3b1da82ec5dfd950be6 --candidate-apk-sha256 CANDIDATE_HASH --baseline-apk-sha256 BASELINE_HASH
```

MIUI 必要时在采样前辅助 `am start` 带到前台；该步骤不计入查询延迟。基线与候选须使用相同测量补丁、设备、输入模式、来源/授权、目标和暖机设置。process-cold 不等于系统 PM/文件缓存全冷。多来源开关不代表联系人/日程权限已获批或目标数据存在。draw/交换链提交不是物理显示时间，Robolectric 的 wall-clock 也不是手机性能。

## 最终本地验证

最后调度调整后的 [完整本地日志](D:/Android/Builds/OmniFlow-search-personalization-20261117/local-validation-fast-submit-final.log) 与 [JUnit XML](D:/Android/Builds/OmniFlow-search-personalization-20261117/junit-fast-submit-final) 确认：**Debug、Benchmark 各 454 项通过，失败/错误/跳过均为 0**。两种 Lint 各 0 错误、61 警告，两 APK 构建成功；[Search Python](D:/Android/Builds/OmniFlow-search-personalization-20261117/python-search-fast-submit.log) 312 项、[测量 Python](D:/Android/Builds/OmniFlow-search-personalization-20261117/python-measure-fast-submit.log) 11 项通过。

[APK-VERIFICATION.json](D:/Android/Builds/OmniFlow-search-personalization-20261117/APK-VERIFICATION.json) 核验两个普通 APK：包名 `dev.omniflow.search`，0.26.19-dev / 38，minSdk 24 / targetSdk 36，无 instrumentation，v2 签名与复制后哈希通过。均使用本地 Android Debug 证书，Benchmark 是 R8 优化且不可调试的本地候选，不是生产签名发布。

| APK | SHA-256 |
|---|---|
| [Debug](D:/Android/Builds/OmniFlow-search-personalization-20261117/OmniFlow-Search-0.26.19-dev-debug.apk) | `8c311ef21c237d6e1364dc387b36890e9bb99a61d550a5a3d9103886add7e357` |
| [Benchmark](D:/Android/Builds/OmniFlow-search-personalization-20261117/OmniFlow-Search-0.26.19-dev-benchmark.apk) | `2473403fdf1f3a851c3d75a2b8ca0fefe39afad6712c8c61646ec621d48d4cf9` |

证书 SHA-256 为 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。隔离 Android 功能 9 项及真实 DocumentsUI 选图/裁剪/删除原图后持久显示已留证，不扩大为所有第三方提供方、全部入口迁移或普通包升级。自定义图标 93 样本、设备设置恢复和最终安装/交付边界统一见 [最终验收记录](D:/Android/Builds/OmniFlow-search-personalization-20261117/VALIDATION.md)。

## 性能结果与保留问题

同机、同 APK 对照采用 InputConnection，不包含外部 IME 延迟。下列轮次独立分析，不合并样本；p50/p95 为 nearest-rank，小样本门槛仅作复查信号，不是显著性证明。

| 场景与证据 | 观察与限制 |
|---|---|
| [应用范围成对试验](D:/Android/Builds/OmniFlow-search-personalization-20261117/perf-analysis-paired-final/REVIEW.md)，每版 270 有效样本、18 组各 n=15 | 首批 p50 在 **16/18 组改善**。英文 replace 首屏图标 p50 **108.5→157.4 ms** 的回退保留；不能被首批中位数改善掩盖。拼音 compose/commit 首批 p95 的原始 **433.6/439.5 ms** 样本完整保留。 |
| [compose/commit 定向复查](D:/Android/Builds/OmniFlow-search-personalization-20261117/perf-analysis-tail-recheck/REVIEW.md)，每版 90 有效样本 | 仍用混合语言、相同 warmup，原两处拼音尾值本轮未重现（候选 p95 为 **94.7/115.3 ms**）；这不证明根因消除。未复查英文 replace 图标回退。英文 commit 全绑定出现 **654.3 ms** 尾值，首批已在 174.2 ms 左右出现，两指标分别保留。 |
| [多范围开启试验](D:/Android/Builds/OmniFlow-search-personalization-20261117/perf-analysis-multi-final/REVIEW.md)，每版 45 有效样本、9 组各 n=5 | 首批 p50 在 9/9 组下降；联系人/日程权限均未授权，目标仍是应用，不能称完整多来源内容检索已验收。全绑定的中文 replace、拼音 compose 辅助尾值仍保留。 |

首批、目标、首屏图标与 frame_commit 分开报告；`all_sources_complete` 存在已确认的 runner 提前快照窗口，缺失只报计数，不置零或据此比较延迟，也不据此断言生产来源失败。当前结果支持限定场景下首批中位数改善，同时保留图标回退与长尾；不写“全部性能通过”或“无回退”。
