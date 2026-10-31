# Search v0.22.3-dev：来源与快捷入口菜单闪退修复

日期：2026-10-31  
仓库：`sunsimilarsun/OmniFlow`  
基线：`feature/search-glass-consistency-efficiency-20261031` @ `d999265c27e33e2a67db81e30043088f2dbeb54b`  
修复分支：`fix/search-sources-menu-crash-20261031`  
升级候选：`0.22.3-dev` / versionCode **8** / applicationId `dev.omniflow.search`

## 现象与证据

用户报告：从主界面菜单点击“搜索来源与快捷入口”（搜索方式与快捷入口）后闪退，无法进入管理页。

在 v0.22.2-dev 中，Settings/Catalog 原本稳定的原生 Activity 窗口被改为与 SearchMain 一样的 `windowIsTranslucent=true` 全屏磨砂主题，并同时引入第二层 `FLAG_BLUR_BEHIND`、系统模糊状态监听与动态开关控件着色。Windows 本地 APK 编译、JUnit 与源码静态测试虽已通过，但没有真实设备启动验收。**没有用户设备的 AndroidRuntime 堆栈，目前不能确认是哪一个 WindowManager/OEM/View 操作引发崩溃。**

本轮采取隔离新引入的启动风险而非重构搜索规则：优先恢复可进入的来源管理，待取得 Logcat 后再逐项恢复子页面跨窗口磨砂模糊。

## 源码修复

1. `AndroidManifest.xml`：主 Search 继续使用 `Theme.OmniFlowSearch.Frosted`；`SearchSettingsActivity`、`SearchCatalogActivity` 改为 `Theme.OmniFlowSearch.SafePage`，仍为内部非导出 Activity，Manifest 其他权限、搜索接口及 ACTION_PROCESS_TEXT 保持不变。
2. `res/values/styles.xml`：SafePage 的 `windowIsTranslucent=false`、`backgroundDimEnabled=false`，使用本地稳定背景。白天 `#f0f3f6`、系统深色 `#172026`，主题背景在 Activity 内容首次显示前也有明确颜色，避免透明空窗合成黑底。
3. `SearchGlassPageWindow.kt`：对于 Settings/Catalog 不再注册系统跨窗口模糊监听或调用 `setBlurBehindRadius`；清理 `FLAG_BLUR_BEHIND`，使用 `OmniPalette.screen` 作为不透明底层，玻璃卡片/按钮/输入框仍保留。WindowManager 外观操作使用 `runCatching` 隔离 OEM 异常，并写入 logcat，不能以外观失败阻断来源管理。
4. `OmniNativeUi.kt`：`tintGlassSwitch` 对厂商开关 Drawable 着色调用加入隔离，失败回退原生控件而非让整页抛出未捕获异常。
5. `SearchSettingsActivity.kt`：以 `renderFullPage()` 渲染原始全部功能；若出现 `RuntimeException`，不清空存储，而是显示简化恢复视图，提供 **复制现有规则备份** 与 **重新加载**，同时使用 `Log.e("OmniFlowSearch", ...)` 保留异常堆栈。
6. `build.gradle.kts` 升至 v0.22.3-dev+8，允许覆盖升级现有 v0.22.2-dev+7 测试版（前提：沿用相同签名）。
7. 原透明窗口/视觉一致性静态测试已经针对安全回退策略更新，新增 `tools/test_search_settings_crash_recovery_20261031.py`。

**数据保护**：不改 `search_rules_v1`、快捷入口存储 `search_picked_shortcuts_v1`、应用独立沙箱或权限。不得建议为了修复闪退而清除存储或卸载；若签名不同导致 `adb install -r` 失败，应先核验签名，不通过清除数据“修复”。

## 验收状态

- 源码：已提交到独立 GitHub 分支（无 PR 合并）。
- 本轮 Android Gradle/JUnit/Lint/APK：**NOT RUN**。当前运行容器没有 Android SDK/Gradle。
- 本轮真机复现及恢复确认：**NOT RUN**。尚无 ADB 设备及真实 AndroidRuntime 崩溃堆栈。
- GitHub Actions：未运行，仍按用户要求逐次授权。
- 结论：**修复候选，不宣称手机闪退已被证实解决。**

## Windows 本地构建与测试

从仓库根目录执行，不使用 Mac：

```powershell
git fetch origin
git switch fix/search-sources-menu-crash-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031 tools.test_search_settings_crash_recovery_20261031
powershell -File scripts/build_search.ps1
```

本地脚本运行 `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。安装前核对 APK versionCode 8 与签名；沿用此前 Debug 签名才可直接覆盖：

```powershell
adb install -r apps/search/app/build/outputs/apk/debug/app-debug.apk
```

## 真机复现/通过标准

1. 从桌面打开 Search，点击菜单 → 搜索来源与快捷入口。**必须进入完整设置页，不出现闪退或安全降级视图。**
2. 快速退出/重新进入十次，系统深浅主题各测试，切换键盘/旋转/后台恢复。
3. 进入“从入口目录点击添加”，返回并重复，页面不能崩溃。
4. 打开一个现有规则进行编辑但取消；验证不改变配置。再测试合法来源添加、停用、排序、删除并重启保持。
5. 检查 `0.22.2-dev+7` 覆盖升级后的规则、默认来源、已选快捷方式都保持。
6. 主 Search 仍可透出底层背景，Dock 点击即搜索，且不因设置页使用稳定主题而出现黑色搜索主页。
7. 不支持系统模糊/API24/深色模式时验证子页面安全底色与按钮对比度。

## 必须保留的崩溃日志

如果仍闪退，在 Windows PowerShell 中启动日志监听，再手动操作菜单：

```powershell
adb logcat -c
adb logcat -v time AndroidRuntime:E OmniFlowSearch:E ActivityTaskManager:W '*:S'
```

或闪退后导出：

```powershell
adb logcat -b crash -d -v time > Search-settings-crash.txt
```

若出现 `FATAL EXCEPTION`、`Caused by`、`SearchSettingsActivity` 或 `SearchGlassPageWindow`，记录异常类型及堆栈行号即可定位真实根因；日志中如包含联系人、搜索词或其他隐私数据，应先遮蔽。用户提供 Logcat 后优先按真正的异常点修复，而不是反复扩大兼容兜底。
