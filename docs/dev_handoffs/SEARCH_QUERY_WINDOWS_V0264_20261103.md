# Search 0.26.4 查询窗口与入口会话优化交接

日期：2026-11-03。仓库：`sunsimilarsun/OmniFlow`。远端本轮核查仍为 `e8124b2abdf18abe6072d6a66773807f7c9e5b9c`（0.25.4-dev+18）。继承附件完整 0.26.3-dev+22 源码候选，版本改为 **0.26.4-dev / versionCode 23**。

**交付是累计源码替换包，不是完整仓库，不是APK；本轮没有推送、创建PR、合并main或触发Actions。** 按“先继续优化”的安排，本批只执行离线回归，未启动Android统一构建、Lint或设备操作。当前运行环境也没有Gradle、Android SDK或完整仓库检出。

## 1. 本轮解决的实际问题

### 1.1 静态保存入口仍逐词读取并提前截断

原SearchMainActivity对每个词调用NativeStaticShortcutStore.search；其单次最多取8项。真正满足全部条件的入口可能在每个单词的前8项之外，因此最终排序无法补救。

新SearchStaticShortcutQuery每次只读取一次现有权威引用存储，逐行联合匹配全部词，再排序/限制候选；不扫描安装包、不启动任何入口、不创建另一份索引。匹配使用入口名称、父应用名称和包名三个真实字段，复用NativeAppNameMatcher及NativeLocalSearch现有ICU转写入口。转写结果只在当前查询内去重；低版本或转写不可用时保留字面搜索，不承诺拼音能力。

隐藏过滤先于静态候选排序。引号短语必须在一个真实字段内连续出现；拼音证明不得绕过这一规则。静态结果的指纹、发布包、声明组件与ID仍由现有Store.item构造，启动时的重读、指纹与版本保护保持。原search接口为未改动的其他调用方保留，主搜索不再使用其8项预览链。

### 1.2 分类筛选被“全部”页的前56项挤掉

原流程在QueryBatch中只保存全局前56项，然后分类页筛选这56项。如果高优先级应用/入口占满前56项，即使已有联系人或日程候选，切类也可能显示空白。

新流程先对有界候选统一排序去重，最多保留4096项作为瞬时投影输入；随后一次生成“全部+五个分类”的窗口，每页仍最多56项。查询快照最多保留336个列表引用，不在每次滑动时重查Provider或重新排序；相同结果对象可以被两个窗口引用，不复制业务数据。

界面显示“本批匹配/显示数量”，不是设备上全量数据总数。原来源读取限额和失败提示保留；达到分类窗口或排序上限时明确提示。没有扩大每帧绘制数量，也没有实测FPS或内存收益。

### 1.3 创建器入口在异步转交时丢失会话守卫

确认实际路径为 SearchAppChoices.withVisibleShortcut → NativeStaticShortcutStore.openAsync → 非静态分支调用旧NativeLocalSearch.openAsync。原最后一段没有接收上游的会话/隐藏偏好检查，创建器Intent后台解析结束后只检查isFinishing/isDestroyed，可能在页面暂停但未销毁时仍启动。

本批新增NativeLocalSearch.openInSession并保留原openAsync签名；静态适配器把原isCurrentSession原样传递。开始执行与真正启动前均检查该守卫及窗口可见性，创建器后台解析后的UI回调也复验。旧调用仍有可见性保护；复杂会话必须由调用方提供正确守卫。

这不等于用户原设备“页面不在台前”误报已经修复：原静态launch的可见性机制未被放宽，仍须同设备复测。

## 2. 同步减少的重复工作与数据驻留

- 排序前统一规范化/去重短语和关键词，避免每个结果重复准备短语规则。
- 最终排序的逐行处理、排序比较和去重阶段支持取消；静态引用读取前后及逐行匹配支持取消。
- 已取消任务不再向UI投递包含整个查询结果的回调；暂停时释放分类查询快照，返回后按现有流程重新查询。
- 去掉主搜索合并时重复追加fullQueryAppHits的列表操作；相应拼音证明仍保留。
- 权限过滤、隐藏偏好、目标身份复验、默认来源保护、原分帧/R8配置及全部0.26.0—0.26.3功能保留。
- 没有新增Manifest权限、运行时依赖、存储schema、后台服务或跨APK功能。应用偏好仍沿用0.26.3的v2兼容边界。

## 3. 实际验证与边界

| 检查 | 结果 | 不能替代 |
|---|---|---|
| 纯生产Kotlin策略编译/JVM执行 | **271/271 PASS**：旧248项复跑+新23项 | Android框架、UI、设备性能 |
| 生产NativeLocalSearch和SearchStaticShortcutQuery全文编译及JVM夹具 | **51/51 PASS**：旧22项+新29项 | Android SDK类型检查、真实磁盘Store/ICU、Provider或ROM |
| 定向Python回归 | **122/122 PASS**：原105项保留+新17项 | 全仓历史门禁与运行时测试 |
| 应用器临时Git测试 | **21/21 PASS** | 用户工作树已成功应用 |
| 真实累计载荷升级核对 | 见verification/package-upgrade-smoke.log | 真实上游合并/手机覆盖升级 |
| Kotlin PSI语法 | **39个文件、0错误** | Android类型/资源/链接/Lint |
| Android编译、JUnit、Lint、R8、APK | **NOT RUN** | 不复用旧APK或上批计数当本批通过 |
| 手机、覆盖安装、真实启动/帧时序/包体 | **NOT RUN** | 不报告提升百分比或成功率 |

JVM夹具编译真实NativeLocalSearch、SearchStaticShortcutQuery与排序/窗口策略；Android对象、创建器所有者、静态引用Store和转写结果是可控测试替身。NativeStaticShortcutStore的委托改动另由源码接线保护和语法检查覆盖，未做真实JSON/磁盘/Android集成测试。不要把测试替身复制到产品源码。

本次先跑105项源码检查，发现3项旧断言绑定了旧代码写法/全局截断位置，已将它们更新为分类后限额、预计算短语和真实静态字段的等价保护；没有删除安全或隐私用例。新122项全部通过。

本批重点用例包括：全局前56项之外的联系人可在联系人分类出现；同源多词只读一次；超过旧前8项的静态目标；隐藏项先排除；父应用短语和拼音；短语不跨字段；查询取消不是空结果；创建器请求在排队或UI回调阶段遇到会话过期/隐藏状态变化/窗口关闭均不得启动；正常请求只启动一次。

## 4. 如何应用

本包累计包含前面各批源码。放在仓库外，在完整、干净的OmniFlow工作树执行：

```powershell
python .\apply_to_repo.py D:\Projects\OmniFlow
python .\apply_to_repo.py D:\Projects\OmniFlow --apply
```

接受固定主线相关文件，或者完整0.26.3候选相关文件。混合版本、未提交修改、更新过的源文件及新路径冲突一律拒绝；不要清理或覆盖来绕过保护。

应用器创建 `feature/search-query-windows-v0264-20261103` 独立本地分支，只写入未提交修改，不构建、不提交、不推送、不启动Actions。

后续集中编译时，在完整仓库执行：

```powershell
python tools\verify_search_batch.py --out D:\BuildReports\search-0264.json
```

该入口运行全部test_search_*.py及Debug/benchmark构建、单测与Lint；任何失败不能通过删除旧门禁掩盖。需要JDK17、项目要求的Gradle和SDK36。benchmark仍是本地debug签名优化包，不是生产签名发行。

## 5. 风险和仍未实现内容

分类窗口只基于本批有界候选，不解决系统可见性、应用枚举512项限制、联系人共享读取预算、历史别名候选等所有召回问题。无空格中文的完整词典分词、更多目标应用内搜索适配、真实数据源并行调度与系统超时控制仍待后续。

本次没有新增全类型拖拽/撤销删除、完整备份所有分区、损坏数据统一恢复中心、Root/Shizuku执行后端、OCR/扫码/屏幕提取或跨APK业务。没有把产品待办改成全部完成。

设备验收仍必须覆盖：多类别大量候选连续滑动；快速改词/撤权/后台后返回；静态入口更新/卸载/指纹变化；创建器返回及隐藏变更；助手取消/撤销、固定入口启动；同签名升级；实际模糊/输入法/内存与帧期限。

## 6. 依据

本轮实际读取GitHub main、AGENTS、NativeStaticShortcutStore与SearchResultScope，固定源Blob已核对；0.26.3附件的46个载荷哈希已全部核对。采用现有工程接口，没有擅自改变任务栈或权限机制。

Android机制参照官方Activity和CancellationSignal说明，链接只作为接口依据，不代表设备通过：
- https://developer.android.com/reference/android/app/Activity
- https://developer.android.com/reference/android/os/CancellationSignal
