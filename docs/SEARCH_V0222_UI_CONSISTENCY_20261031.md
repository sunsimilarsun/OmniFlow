# OmniFlow Search v0.22.2-dev · 视觉一致性优先交接

日期：2026-10-31  
分支：`feature/search-glass-consistency-efficiency-20261031`  
基线：`fix/search-frosted-transparent-window-20261031` @ `9b01db8b823a394dd82b1226914d3439b9af2adf`  
候选版本：`0.22.2-dev` / versionCode 7 / `dev.omniflow.search`

## 优先级冻结

**视觉一致性 ＞ 操作效率 ＞ 新搜索功能。** 本轮不增加新的搜索源、协议、查询语法、跨 APK 数据依赖或系统权限，也不修改 Search 默认来源、Dock 点击即搜索、快捷入口保存与身份校验语义。

## 已实际修改源码

### V1：三页面共享玻璃设计

- `AndroidManifest.xml`：SearchMain、SearchSettings、SearchCatalog 全部指定 `Theme.OmniFlowSearch.Frosted`；仅主入口 `exported=true`。
- `SearchGlassPageWindow.kt`：为设置页及入口目录统一实现透明窗口、关闭黑色系统 dim、Android 12+ `FLAG_BLUR_BEHIND`，监听系统模糊开关并在关闭时恢复有透明度的背景色；离开页面移除监听。
- `OmniNativeUi.kt`：增加用于长页面的 `pageBackdrop`/`pageFallbackBackdrop`，以及共享输入框、按钮、开关视觉和状态/导航栏图标明暗处理。浅色和深色模式的长页面仍保留文字对比度。
- `SearchSettingsActivity.kt`：去除不透明 `palette.screen` 底色，继承透明磨砂窗口；按钮、开关和手工规则/JSON 编辑框复用统一玻璃材质。
- `SearchCatalogActivity.kt`：去除不透明底色；文本输入、类别选择器、扫描按钮、添加按钮、入口卡片采用相同玻璃调色板，类别弹出项跟随明暗主题。
- `SearchMainActivity.kt`：在已有轻量玻璃主页的主题刷新中同步系统状态栏和导航栏图标颜色。避免在浅色壁纸上出现难以辨识的白色系统图标。

### E1：操作效率

- `FloatingSearchPanel.kt`：清除按钮和菜单按钮触控区域扩大为 48dp；新增可重复使用的非模态状态提示卡。
- `SearchMainActivity.kt`：普通消息改为结果区内的非阻塞提示；来源配置、确认和诊断仍使用需要的交互对话框。
- `SearchCatalogActivity.kt`：连续输入 140ms 合并刷新，避免每次键入都重建最多 80 张候选卡；切换分类立即刷新，退出页面取消待执行任务。
- `SearchSettingsActivity.kt`：来源操作按钮及已选择快捷入口删除按钮的点击高度扩至 48dp。
- `build.gradle.kts`：候选版本更新为 `0.22.2-dev+7`，避免覆盖安装时 versionCode 回退。

## 明确保留的边界

- 单一输入，底部 Dock 仅有能接收关键词的来源，点击即搜索、没有临时选中状态。
- 搜索框左图标始终代表持久化默认方式。
- 快捷方式来自已授权、公开 Android 接口，不读取目标 App 私有数据。
- 不依赖旧 Core、Flutter、其他八个独立 APK；不改变 Launcher/Home 默认角色。
- 弹窗仍用于删除、覆盖、目标 App 试运行等需要明确确认的操作。**不将有风险动作改为静默执行。**

## 源码检查与真实验收

新增加 `tools/test_search_glass_consistency_20261031.py`，并更新了旧的 `tools/test_search_frosted_window.py`，后者现在要求三页面共享透明磨砂主题。上述测试为源码/Manifest 静态约束，不是 Android 渲染或安装证明。

**本轮 Android Gradle、原生 JUnit、Android Lint、APK 签名、真机/模拟器验收：NOT RUN。** 不把 v0.22.0-dev 的历史编译结果当作 v0.22.2-dev 证明。当前环境没有 Android SDK，也未触发 GitHub Actions。

### Windows 本地构建（不使用 Mac）

在已配置 JDK 17、Gradle 8.13、Android SDK 36 的 Windows 环境，从仓库根目录运行：

```powershell
git switch feature/search-glass-consistency-efficiency-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window tools.test_search_glass_consistency_20261031
powershell -File scripts/build_search.ps1
```

### 真机验收

1. 深浅模式、自动跟随系统、不同亮度/颜色壁纸，验证三页面文字与按钮可辨识。
2. Android API 24/29（无系统模糊）、31/35/36（模糊开启/关闭），验证透明背景与灰色玻璃回退无黑屏。
3. 设置页和目录前后台切换、系统模糊切换、旋转、深色模式切换，验证监听释放与无残影。
4. 中文输入法、横屏、窄屏/大字号、键盘弹出/收回、系统状态栏和导航栏图标对比度。
5. 菜单/清除按钮 48dp 可点击、非模态提示不会挡住输入、目录快速输入不丢词。
6. `0.22.0-dev+5` 到 `0.22.2-dev+7` 覆盖升级后，规则、默认来源、快捷入口和权限偏好保留；无需旧 Core 数据迁移。
7. 真实 App Shortcuts、联系人和公开 App Search 功能不回归。

## 后续

优先完成本地编译和真机 UI 观察，针对真实问题微调玻璃透明度、对比度和长列表刷新。新搜索能力（历史、OCR、QR、跨 App 搜索）暂不推进。GitHub Actions 继续逐次授权，未获本轮授权不运行。
