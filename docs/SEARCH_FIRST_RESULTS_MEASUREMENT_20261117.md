# Search 输入到当前有效首结果：本地测量

此工具不测“屏幕是否已有旧行”，也不把查询线程完成当作渲染完成。它在独立 `dev.omniflow.search.perftest` 包中启动真实 SearchMainActivity，由同进程 Instrumentation 在 UI 线程调用真实 EditText.setText，经过真实 TextWatcher、查询、结果投影和视图绑定。ADB 命令传输不进入计时间隔；也不包含键盘触摸到 IME 提交文本的时间。

## 构建与隔离

仅在显式 `-PsearchPerf=true` 时把 `app/src/perftest/java` 与 `app/src/perftest/AndroidManifest.xml` 加到 benchmark 构建，并使用独立 applicationId。普通 debug/release/benchmark 不应包含 Instrumentation 或自动输入。Main 中 telemetry 默认无 listener，不写日志/文件、不记录输入文本；测试 runner 才启用。

基线 **45942443a1f567d28d9640323989a26d9cd0e929** 与优化版均需施加完全相同的 telemetry、Main 插入点、perftest harness 和 Gradle 隔离开关，然后各自本地构建同样 R8/签名/配置的 benchmark。已存在的原始 0.26.17 APK 没有这些钩子，不能和有钩子的 APK 冒充完全相同测量。保存两个产物 SHA-256、源 SHA、公共测量补丁 diff、设备/配置和原始 JSON。

本轮没有授权触发 GitHub Actions。安装和启动真机由主任务统一执行；应用内 runner 本身不安装、不启动 ADB、不清空生产包，外部设备采样驱动负责 ADB 调度。

## 插入点（由 MainActivity 的维护者接入）

- TextWatcher 记录 `SystemClock.elapsedRealtimeNanos()`，仅真实文本变化更新；内部准备完成/权限变化重新调度同一文本时保留原值。
- `SearchQueryTelemetry.begin(generation, raw.length, inputAtNs)`：新代际调度起点，应覆盖配置尚未到达期间的等待。空输入不生成测量。
- `stage(generation, "query_enqueued")`：提交 queryWorker 前。
- `stage(generation, "worker_start")`：worker 刚进入，任何解析/枚举之前。
- `stage(generation, "first_batch")`：第一批模型结果就绪；即使为空它也不是有效首结果指标。
- `stage(generation, "presentation")`：接受当前代际投影、准备呈现。
- `watchFirstDraw(generation, root) { currentValidCardOrNull }`：每次呈现可调用，但每代只注册一次。闭包必须动态返回**当前代际且已重新绑定动作、通过权限/隐藏过滤的真实卡片**，不能返回旧行、heading、notice、通用网络查询按钮。内部再次验证 attached、shown、enabled、尺寸与屏幕可见矩形。
- `cancel()`：Activity 销毁/采样结束时解绑观察器。不能在每次同文本重新调度时抹掉原输入时间。

目录完成时如应用快捷菜单已打开，查询刷新延后到 dismiss，保留软 TTL 刷新。确定性回归覆盖“快照已发布、完成回调未处理”的交错：菜单和当前查询代际保持不变，关闭菜单后仍刷新当前输入并恢复可用卡片；它验证刷新时序，不提供设备耗时结论。

## 指标语义

所有事件使用设备 `elapsedRealtimeNanos`。query_enqueued→worker_start 是排队，input→first_batch 是模型阶段，input→first_result_draw 是当前有效卡片所在 view tree 即将绘制时的回调。

API29+且硬件渲染时另记 frame_commit；它表示内容已经渲染并提交 swap chain，**不保证该帧已物理显示**。API24–28 或软件渲染仅有 draw 时不可填写假的 commit=0。要确认显示时间及卡顿，另用 Perfetto FrameTimeline，不能拿 Robolectric wall-clock、postOnAnimation 或 ActivityManager TotalTime 替代。

官方语义：[ViewTreeObserver](https://developer.android.com/reference/android/view/ViewTreeObserver#registerFrameCommitCallback(java.lang.Runnable))。仓库 `tools/search_first_results.perfetto.pbtxt` 提供与 app trace marker 对齐的本地配置；Trace 中 `SearchQuery/*` 是阶段标记，需和相应 FrameTimeline 帧对齐后才能讨论呈现。

## 受控样本

Runner 先检查真实 launcher 列表。英语目标从已安装 OmniFlow/Chrome 标签选择；中文目标需要实际含“设置”的 launcher 标签，拼音使用 shezhi。找不到目标则 setup 失败，不伪装成“搜索耗时超时”。它不调用匹配器/ICU来预生成拼音，因此不提前暖热应用自己的音译缓存。它会在计时前读取系统 PM 标签，所以系统目录/文件缓存不等于完全冷机。

固定配置仅写入独立 perftest 包：apps=true，其他 scopes=false，source rules固定保留Google一条（原生存储要求至少1条），defaultRuleId=google，history=false，app overrides必须为空，keyboard=false，reduceMotion=true。结果不打开、不发送任何消息。此配置隔离了首批应用路径；不能外推全部权限/来源开启时的耗时。

- `mode=warm`：默认 warmup=2轮，iterations=30轮，每轮英文/中文/拼音各一次。
- `inputMode=replace`：清空后等待250ms，再整词输入，覆盖首键/空闲0ms调度。
- `inputMode=append`：先输入 query 去掉末字，60ms后补最后一字。
- `inputMode=backspace`：先输入 query+z，60ms后退格到目标 query。
- `mode=process_cold`：强制一个 case、iterations=1、warmup=0；每次需外部重新开始 Instrumentation 进程。Activity重建不是进程冷启。各次起始进程/PID需主任务另存。

经过主任务协调后可用的设备命令例子（这里未执行）：

```text
adb -s SERIAL shell am instrument -w -r -e iterations 30 -e warmup 2 -e mode warm -e inputMode replace dev.omniflow.search.perftest/dev.omniflow.omniflow.SearchPerfInstrumentation
adb -s SERIAL pull /sdcard/Android/data/dev.omniflow.search.perftest/files/search-first-results-latest.json PATH
```

先保存基线输出，再换同签名优化版，固定设备状态/亮度/刷新率/温度，避免后台更新；建议 ABBA 交替，避免只把时间顺序/缓存差异当收益。权限、候选规模、运行顺序、缺失样本均保留。

## 本轮设备执行记录

MIUI 设备本轮需要辅助前台启动。外部 [run-device-samples.py](D:/Android/Builds/OmniFlow-search-first-results-20261117/run-device-samples.py) 使用 `--foreground-launch`：启动 Instrumentation 后检查前台 Activity，必要时执行 `adb shell am start -W -a android.intent.action.MAIN -n dev.omniflow.search.perftest/dev.omniflow.omniflow.SearchMainActivity`。这一操作发生在查询样本计时前，不计入 input→首结果；`am start` 的 TotalTime 和驱动的整次运行 seconds 均不是查询延迟。这是设备前台启动处理，不归因为网络错误。

驱动在对应采样目录保留 `*-foreground.txt`，并在 `acquisition.json` 记录 `foreground_launch_used`、运行顺序、样本数、PID、报告哈希和采样前后电池状态。基线与候选使用同一驱动方式；首次试跑的配置失败仍按 setup 失败处理，不算应用搜索失败。

本轮已完成初次每版279条和反向顺序每版90条整词复测，共738条正式有效样本。整词合并每语种每版60条，追加/退格各30条，进程冷查询各3条；各轮温度未完全匹配。英文/中文整词不能宣称全面提速，完整每轮数据、p50/p95、失败与验收边界见 [工程验收](SEARCH_FIRST_RESULTS_20261117.md)。

## 离线汇总与有效性检查

```text
python tools/measure_search_first_results.py --input candidate.json --baseline baseline.json --candidate-ref SHA --baseline-ref 45942443a1f567d28d9640323989a26d9cd0e929 --candidate-apk-sha256 HASH --baseline-apk-sha256 HASH --out comparison.json
python -m unittest discover -s tools -p test_measure_search_first_results.py
```

汇总器选同 sample 中**draw 发生时仍为当前代际**的最早有效 draw；新代开始后才到达的旧 draw 无效，但后来的同文本刷新不会抹掉此前已真实出现的首结果。若同次刷新偷偷重置 inputAt 则拒绝。保留 incomplete/censored计数，不用0填补缺失帧。只比较同 fingerprint、SDK、模式、配置、查询目标、暖机轮数。输出每种case每个阶段的样本数/p50/p95及candidate−baseline差值，无显著性推断。

`SearchQueryTelemetryTest` 和 Python tests 仅验证代际、时钟边界、不可见卡片与统计错误处理。Robolectric测试中人工触发 draw不代表真机绘制或速度数据。
