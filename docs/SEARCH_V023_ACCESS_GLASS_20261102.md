# Search v0.23-dev：透明宿主、组件玻璃、助手资格与快捷方式目录

日期：2026-11-02。基线：`338fe1b8e0c19da6de6da6c048082ac4308266f5`（main，v0.22）。
候选源码版本：`0.23.0-dev` / versionCode `6`，包名不变。

## 本轮交付范围

用户已确认 Search 背景透明、组件毛玻璃，并允许增加默认助手、Launcher、Shizuku/ADB、Root 等增强方式。本轮首先接入文字助手、透明搜索宿主、局部玻璃候选和快捷方式诊断。其余增强后端不得冒充已实现。

| 项目 | 源码状态 | 实际边界 |
|---|---|---|
| 搜索主窗口 | 透明主题，移除整屏遮罩与整窗模糊 | 需要真机确认下层应用显示与输入法 |
| 组件玻璃 | API 31+ 用公开窗口 API 在组件范围建立背景子窗口 | 使用 TYPE_APPLICATION_MEDIA，位于交互宿主后方；不截图，不请求悬浮窗权限；视觉未验收 |
| 模糊回退 | 系统禁用、低版本、创建失败时仅组件半透明 | 空白处仍透明；不能将回退表面称为真实模糊 |
| 默认助手 | VoiceInteractionService、SessionService、RoleManager / 系统设置入口 | 选择角色、服务激活、Shortcut Host 资格分开检查；不更换桌面 |
| 语音识别 | 不提供 | 平台要求声明 recognitionService；本版服务明确返回不支持，不录音、不热词唤醒 |
| 系统快捷方式 | 增加缓存型；活动助手可请求其他 Launcher 固定项 | API 30+ cached，API 28+ pinned-by-any；仍需真实系统资格 |
| 快捷方式目录 | 系统、应用选择器保存项、手动配置三来源；40 条/页 | 当前用户资料；系统保留最多 512 条，超过时明确提示，不称为全量扫描 |
| Root | 用户明确点击后的固定 `su -c id -u` 身份诊断 | 12 秒超时、取消与清理；不是 Root 搜索执行后端 |
| Launcher / Shizuku / 无障碍 | 明确显示尚未接入 | 不提供假开关，不自动更改角色或系统设置 |
| 应用内搜索适配 | 保留 v0.22 行为 | 本轮没有增加逐应用参数适配；发现入口仍不等于真实搜索成功 |

普通模式始终保留。联系人、日程权限仍独立管理；只增加助手服务的系统绑定权限，不申请录音、截图、全包可见或跨用户权限。进入“全部快捷方式”仍尊重本机应用搜索开关。

## 用户入口

- 搜索框菜单 → **权限与工作模式** → **设置为默认助手**；返回后重新检查服务与访问资格，而不是把 RESULT_OK 当作授权成功。
- 搜索框菜单 → **全部快捷方式与诊断**；也可从结果列表的“查看全部快捷方式”进入。
- 目录可清空关键词直接浏览；按应用名、入口名、包名筛选。上方显示系统返回数、有效去重数、载入数、匹配数、当前页范围和降级原因。
- 原“由应用选择快捷功能”仍是 ACTION_CREATE_SHORTCUT 创建器，不是完整的系统快捷方式列表。
- 首页每类预览 8 条保持不变；完整目录不调用这条预览查询路径。

## 生命周期与数据安全

助手服务拒绝 assist 数据和截图，不读取前台屏幕内容。系统绑定的三个服务分别由 BIND_VOICE_INTERACTION / BIND_SPEECH_RECOGNITION 保护。

快捷方式读取前、缓存命中前、读取后及启动前重新检查资格。助手身份纳入缓存键；返回主界面时失效缓存。目录在前台监听应用/快捷方式变更；离开时注销监听、取消查询、丢弃过时代次结果。

配置入口绑定原规则快照，已选入口按 ID/名称/包身份通过现有打开链重新核验。单个来源加载失败不覆盖原数据，也不丢弃其他成功来源。

玻璃背景窗口不获取焦点、不接收触摸、不产生整屏 dim；只跟踪可见组件，最多 16 个背景窗口，退出/暂停/系统关闭模糊时销毁。各 ROM 的子窗口合成、位置同步、滚动、IME 和多窗口行为仍需要实际设备验收。

## 本轮已执行验证

环境：容器 JDK 21、Kotlin CLI 1.9.0。没有 Android SDK / Gradle 构建环境，也未连接 ADB 设备。

| 检查 | 本轮结果 |
|---|---|
| 新增源码/XML 门禁 | 18/18 PASS |
| 原有两个 Manifest 边界检查 | 2/2 PASS（更新为 5 Activity / 3 个受系统绑定权限保护的 Service） |
| 纯 Kotlin 策略编译与执行 | 117 项检查 PASS；仅 Android-free 策略，不使用 Android mock |
| 新增快捷方式缓存 JUnit | 源码已提供，NOT RUN |
| 原生 Android 全量 JUnit / Lint | NOT RUN |
| APK 构建、资源链接、签名 | NOT RUN |
| 安装、升级、助手激活、快捷方式真实访问 | NOT RUN |
| 局部毛玻璃、键盘、滚动、方向切换、ROM 兼容 | NOT RUN |
| Root 真机授权、拒绝、取消、超时 | NOT RUN |
| GitHub Actions | 未调用；两份现有工作流均核对为手动触发 |

不得借用 v0.22 的 56 项 JUnit 或旧 APK 构建结果作为本版本通过证据。本轮没有生成可安装的新 APK，没有合并 main。

## 可重跑的本轮检查

```bash
python -m unittest tools.test_search_v023_access \
  tools.test_search_independent_boundary.IndependentSearchBoundaryTest.test_manifest_only_exposes_search_user_entrypoints \
  tools.test_search_v022_integration.SearchUnifiedIntegrationTest.test_public_protocol_and_minimal_manifest -v
kotlinc apps/search/app/src/main/java/dev/omniflow/omniflow/SearchAccessPolicy.kt \
  tools/kotlin/search/SearchAccessPolicyChecks.kt -include-runtime -d /tmp/search-access-policy.jar
java -jar /tmp/search-access-policy.jar
```

完整 Android 构建继续使用仓库现有 `scripts/build_search.ps1` 或 `scripts/build_search.sh`，需项目指定 JDK 17、Android SDK 36 和 Gradle。执行后另记真实结果；以上源代码检查不代替构建。

## 下一步验收与未完成项

1. 在完整 Android 环境执行全部 JUnit、资源编译、APK 与 Lint；旧测试不降低断言，不使用 mock 默认返回值掩盖问题。
2. 验证普通模式 → 默认助手 → 撤销助手的完整闭环；包含“已选角色但服务未激活”“资格仍未获得”“目标 App 没有发布快捷方式”。
3. 在至少一个支持模糊和一个不支持/关闭模糊的设备测试透明背景；检查组件位置、滚动裁切、输入法、返回与旋转。不通过时保留明确回退，不恢复整屏模糊。
4. 验证目录超过 8、40、512 条时的数量和分页；测试创建器少、系统快捷方式多的区别，以及卸载/禁用/撤权后的启动失败。
5. 后续增加用户主动选择的可访问工作资料；当前不查询其他资料。
6. 接入 Shizuku/Root 实际受控执行后端、逐应用搜索适配库；无障碍适配单独实现。Root 检查成功绝不等于这些功能已完成。
7. 旧来源管理/编辑弹窗的全套玻璃样式统一另行推进；本轮首先修改搜索主界面和新增页面。

## API 依据

- Android LauncherApps.hasShortcutHostPermission：当前 Launcher 或活动 VoiceInteractionService。
  https://developer.android.com/reference/android/content/pm/LauncherApps
- ShortcutQuery：FLAG_MATCH_CACHED（API 30）、FLAG_MATCH_PINNED_BY_ANY_LAUNCHER（API 28，助手条件）。
  https://developer.android.com/reference/android/content/pm/LauncherApps.ShortcutQuery
- VoiceInteractionService 与 VoiceInteractionSession：系统绑定、元数据、助手 Activity 启动和禁用 assist 上下文。
  https://developer.android.com/reference/android/service/voice/VoiceInteractionService
  https://developer.android.com/reference/android/service/voice/VoiceInteractionSession
- AOSP 窗口模糊与 LayoutParams.TYPE_APPLICATION_MEDIA：窗口背景模糊、透明/圆角范围，以及父窗口后方子窗口。
  https://source.android.com/docs/core/display/window-blurs
  https://developer.android.com/reference/android/view/WindowManager.LayoutParams
