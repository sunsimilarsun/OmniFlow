# Search：黑底改为真实透明磨砂窗口（2026-10-31）

## 变更范围

- 基线：main `338fe1b8e0c19da6de6da6c048082ac4308266f5`（Search 0.22.0-dev）。
- 分支：`fix/search-frosted-transparent-window-20261031`，候选版本 `0.22.1-dev+6`。
- 仅修改 Search 自身原生窗口与玻璃调色板，不更换搜索 UI 布局、不修改查询/分词/应用快捷方式/来源规则，不恢复 Core、Flutter 或其他 APK 的依赖。

## 黑底原因和修复

旧 `SearchMainActivity` 继承了不透明的 `Theme.Material.Light.NoActionBar`，即使代码调用 `window.setBackgroundDrawable(Color.TRANSPARENT)`，系统合成层仍可能遮住桌面或前一应用。原深色模式的 `fallbackBackdrop=#c017262e`（约 75% 不透明）进一步造成近黑色全屏。

新窗口修复：

1. 只给 Search 主入口指定 `Theme.OmniFlowSearch.Frosted`：`windowIsTranslucent=true`、`windowIsFloating=false`、透明窗口背景、关闭系统默认 dim；Settings 和 Catalog 仍使用原来的常规 Activity 主题。
2. Activity 清除 `FLAG_DIM_BEHIND`，保留 `adjustResize`、现有 IME Dock 和 API 35+ Insets，不增加系统级悬浮窗权限，不改变 HOME 默认桌面。
3. Android 12/API 31+ 在设备支持时设置 `FLAG_BLUR_BEHIND` 和 `WindowManager.LayoutParams.setBlurBehindRadius(38dp)`，让整个透出区域真正模糊；不以适合浮窗/对话框的 `Window.setBackgroundBlurRadius` 作为全屏实现。
4. Android 7–11 或系统临时关闭跨窗口模糊时，回退为仍可透出桌面的半透明浅灰/蓝灰底色（不是纯黑/不透明色），并相应提高搜索框、结果卡和 Dock 的玻璃层对比度。
5. 监听系统模糊开关变化（如省电模式）；禁用时清理模糊 Flag 和半径，Activity 销毁时注销回调。

## 已做与未做

- **源码已修改并写入 GitHub 独立分支**，增加静态单元回归测试 `tools/test_search_frosted_window.py`。
- **Android Gradle、原生 JUnit、Lint、APK 打包、签名、设备视觉回归：NOT RUN。** 当前运行环境没有 Android SDK 和 Gradle；不得把改动说成已经生成新 APK。
- 不修改 GitHub Actions 工作流，不调用 Actions，不直接合入 main。

## Windows 编译与设备验收

从仓库根目录在装有 JDK17、Android SDK 36、Gradle8.13 的 **Windows** 上执行：

```powershell
git switch fix/search-frosted-transparent-window-20261031
python -m unittest tools.test_search_independent_boundary tools.test_search_v022_integration tools.test_search_frosted_window
powershell -File scripts/build_search.ps1
```

真机至少检查 API 24/29（无系统模糊回退）、API 31/35/36（系统模糊开启/关闭）、亮暗模式、透明背景是否看到桌面/前一 App、是否仍能关闭 Search、输入法弹出/收起时 Dock 紧贴键盘、旋转/大字体、从 `0.22.0-dev+5` 覆盖升级后来源和快捷方式数据未丢失。尤其注意不同厂商 ROM 与系统省电模式可能禁用跨窗口模糊：此时应该仍然半透明，但不宣称一定存在真实模糊。
