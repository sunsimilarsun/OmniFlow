# Search v0.24-dev：普通模式静态快捷方式发现与原目录接入

日期：2026-11-03。父提交：`cdda74e3ab13cc472031d8c2c0a9c809a943f4ef`（v0.23 透明组件玻璃与助手候选）。主线核对为 `338fe1b8`，本批不修改 main。
候选版本：`0.24.0-dev` / versionCode `7`；包名仍为 `dev.omniflow.search`。

## 本批解决的问题

“添加搜索与快捷入口 → App 功能直达”原先只列出三个内置 Deep Link，并非系统只找到三个功能。本批在原分类中增加可见应用自行声明的 `android.app.shortcuts` 解析路径。普通模式即可扫描，不要求默认桌面、助手、Shizuku 或 Root，也没有增加 QUERY_ALL_PACKAGES。

这不是 SearchEVO 源码移植：依据 Android 公开接口独立实现，没有复制其反编译代码、十三条内置规则或专有资源。

## 实际接线

| 项目 | 本批实现 | 边界 |
|---|---|---|
| 发现 | PackageManager 查询当前用户可见的 MAIN/LAUNCHER 组件，GET_META_DATA、loadXmlMetaData、目标 Resources | 不是所有用户、所有安装包或任意 Activity 页面枚举 |
| 解析 | 本地化名称、长名称、启用状态、图标资源引用、有序多 Intent、Action/组件/Data/MIME/Category、String/Boolean/Int/Float Extras | 图标资源已识别保存；显示仍主要沿用父应用图标，不宣称已完成快捷方式专属图标加载 |
| 展示 | 原 App 功能直达分类同时展示三条预置和静态声明，标明来源、数量、失败与截断原因 | 发现声明不等于可运行，不虚构成功率或增加数量 |
| 分页 | 原目录改为每页 40 条，可搜索和翻页 | 扫描限额仍明确显示，不把分页数冒充全量数量 |
| 试运行 | 用户点击后后台重读声明和校验目标，完整准备所有 Intent 后 startActivities | 扫描不启动应用；试运行可能按声明打开多个页面并重置该任务栈，先提示 |
| 保存 | 返回后用户明确确认正常，再复验并保存引用 | 保存包名/声明组件/ID/指纹等，不持久保存任意 Intent URI 或外部 Bundle |
| 检索 | 已确认静态入口纳入首页本机搜索；与系统快捷方式按包名和 ID 去重 | 首页仍每类预览 8 条；不在每次输入时扫描所有安装包 |
| 管理 | “全部快捷方式与诊断”可浏览、打开、移除静态选择项，并有添加入口按钮 | 此类设备绑定引用暂不包含在普通规则 JSON 导出内；旧统一设置列表尚未重新排版 |
| 原功能 | 保留 v0.23 透明背景、组件玻璃候选、助手资格与系统快捷方式通道 | 本批没有重新证明上一版的 Android 构建或设备兼容性 |

主要链路：`SearchEntryCatalog.discover → NativeStaticShortcuts.scan → StaticShortcutXml → SearchCatalogActivity 试运行/确认 → NativeStaticShortcutStore → SearchMainActivity / SearchShortcutDirectory → NativeStaticShortcuts.prepare/launch`。

## 执行约束及完整性

- 当前版本仅执行发布应用内部的可导出、已启用、权限已满足的 Activity。非导出、停用、含跨包 Intent、隐式目标不唯一的声明保留不可用原因，不申请提升权限或偷偷替换目标。
- 全栈保留顺序；String、Boolean、Int、Float 不互相转换。按 Android 静态快捷方式语义为首 Intent 设置 NEW_TASK / CLEAR_TASK / TASK_ON_HOME。不是把多 Intent 简化成最后一条。
- 当前签名证书、versionCode、lastUpdateTime、完整参数与最终解析组件均参与指纹。应用更新、参数变化或解析目标变化后，旧引用不可直接执行，需再次试运行确认。
- 读取前、执行前检查本机应用搜索范围；旧结果还核对已保存 ID、名称、包名、指纹和存储修订。页面离开、查询取消或过时代次不得自动启动应用。
- 仅接受明确类型的声明参数，不反序列化任意 Parcelable，不接受 URI grant、selector、ClipData 或外来 Intent flags。不会通过后台扫描拨号、发送、支付或启动应用。
- 存储损坏不自动清空覆盖；单个 APK/声明失败不会丢弃其他应用成功结果。静态保存损坏也不阻断原有网页/应用来源。
- 扫描范围：最多 1024 个可见启动组件、2048 个静态候选、每文件 128 个 shortcut、8 个 Intent/shortcut、64 个 extra/Intent、30000 个 XML 事件、深度 32；已选引用最多 512。达到限额会报告截断。
- Launcher/助手通道获取动态或固定快捷方式，静态 XML 通道读取应用打包声明；两者并存，不能互相替代。没有复制目标应用私有数据。

## 本轮实际验证

环境具备 JDK / Kotlin CLI 1.9.0，没有 Android SDK、Gradle 或 ADB 设备。本地工作目录是相关文件的部分快照，不是完整仓库。下面只报告实际执行的检查：

| 验证 | 结果 | 不能代替什么 |
|---|---|---|
| 纯 Kotlin 生产解析器/策略 + 独立 XML 夹具 | 38/38 PASS | 夹具使用 JVM StAX，不是 Android 二进制资源解析或 PackageManager 真机 |
| 新增源码接线检查 | 18/18 PASS | 源码断言，不是 Android 功能测试 |
| v0.23 源码回归检查 | 18/18 PASS | 保留原有检查，调整版本及委托入口断言 |
| 原两项 Manifest 边界回归 | 2/2 PASS | 不是完整历史测试集 |
| 本地 21 个 Kotlin 文件 PSI 语法检查 | 0 语法错误 | 不是 Android 类型检查、链接或资源编译 |
| Android 全量 JUnit / Lint / Gradle | NOT RUN | 无 SDK/Gradle 环境 |
| APK 生成、签名、安装及覆盖升级 | NOT RUN | 本批无新安装包 |
| 真实 App 静态资源、ROM、分包、启动成功率 | NOT RUN | 需连接设备逐项验收 |
| GitHub Actions | 未调用 | 工作流核对为手动触发 |

没有把 SearchEVO 的表现、上一版 JUnit 或旧 APK 构建记录算作本批通过证据。

### 重跑本批离线检查

在完整仓库根目录：

```bash
bash tools/run_search_static_checks.sh
python3 -m unittest \
  tools.test_search_independent_boundary.IndependentSearchBoundaryTest.test_manifest_only_exposes_search_user_entrypoints \
  tools.test_search_v022_integration.SearchUnifiedIntegrationTest.test_public_protocol_and_minimal_manifest -v
```

在具备 JDK17、Android SDK36 和 Gradle 的环境，再执行原有 `scripts/build_search.ps1` 或 `scripts/build_search.sh`；它们的 Android 构建结果必须另记，不能由离线检查推断。

## 真机验收清单

1. 不设置助手或桌面、不给 Root，安装包含公开静态快捷方式的测试 App；原 App 功能直达分类能发现名称、显示来源和正确数量。
2. 空关键词浏览超过 80 项候选仍可翻页；本机应用搜索关闭时不扫描或运行静态入口。
3. 单 Intent、多 Intent、中文/本地化名称、Boolean/Int/Float/String 参数分别验证；目标确实到达正确页面，不以 startActivities 无异常代替功能成功。
4. 非导出、权限不足、停用、跨包及多处理器入口明确不可运行；某个 APK 资源错误不拖垮目录。
5. 试运行取消、不正常打开、后台、旋转、进程重建不自动保存或启动；确认后保存可重启检索和移除。
6. 更新/卸载/停用目标应用，旧卡片必须失效；同包同 ID 的系统与静态入口不重复堆叠。
7. 检查 v0.23 透明主界面和权限设置未回退，旧网页/Deep Link/快捷方式创建器规则仍可用。

## 后续而非本批完成

专属快捷方式图标显示、Android 仪器化夹具、设备资料扩展、系统设置专用解析、更多经过版本验证的预置规则、无障碍填词兼容、Root/Shizuku 执行适配仍需单独推进。

## 公开实现依据

- Android 静态快捷方式声明与 Intent 栈：https://developer.android.com/develop/ui/compose/system/shortcuts/creating-shortcuts
- 静态快捷方式任务栈行为：https://developer.android.com/develop/ui/compose/system/shortcuts/managing-shortcuts
- PackageItemInfo.loadXmlMetaData：https://developer.android.com/reference/android/content/pm/PackageItemInfo
- Resources.parseBundleExtra：https://developer.android.com/reference/android/content/res/Resources

