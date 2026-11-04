# OmniFlow Search — 独立 Android APK

当前文档基线：`0.25.4-dev` / versionCode `18` / `e8124b2abdf18abe6072d6a66773807f7c9e5b9c`。本次仅整合文档，不修改版本或业务实现。

安装身份 `dev.omniflow.search`；原生 Kotlin，minSdk24、compile/targetSdk36，JDK17。源码包名暂保留 `dev.omniflow.omniflow`。不依赖Core、FlutterEngine、WebView、Media3或其他业务APK；规则、偏好和设备入口归Search。

## 产品与事实入口

[统一产品文档](../../docs/product/README.md) · [PRD](../../docs/product/SEARCH_PRD.md) · [UI](../../docs/product/SEARCH_UI_SPEC.md) · [权限/快捷方式](../../docs/product/SEARCH_ACCESS_SPEC.md) · [状态与证据](../../docs/product/SEARCH_STATUS.md) · [验收](../../docs/product/SEARCH_ACCEPTANCE.md)

当前记录包括应用/联系人/日程、来源管理、公开应用内搜索适配、静态与系统快捷方式、透明组件玻璃、横线分类/滑动及优化构建。系统引用保存后执行仍检查宿主资格；不能宣称撤销助手后一定可用。历史、完整语法、OCR、内置扫码、跨APK及Root/Shizuku执行的缺口详见状态表。

## 本地构建

```powershell
python -m unittest discover -s tools -p "test_search_*.py"
powershell -File scripts/build_search.ps1
powershell -File scripts/build_search_performance.ps1
```

构建需要配置SDK36/JDK17及工程指定Gradle。Debug输出目标 `app/build/outputs/apk/debug/app-debug.apk`；benchmark目标 `app/build/outputs/apk/benchmark/app-benchmark.apk`。benchmark继承R8/资源收缩，是本地debug签名的不可调试优化包，不等于生产签名Release。

PR #136记录过对应版本的本地测试/Lint与benchmark哈希，详见状态表；本次文档整合未复跑Android或设备测试。不得清数据/卸载来掩盖升级问题，也不因旧Core迁移退役而丢弃当前Search配置。

[整合前工程README及历史版本记录](https://github.com/sunsimilarsun/OmniFlow/blob/e8124b2abdf18abe6072d6a66773807f7c9e5b9c/apps/search/README.md)。批次报告仍在原路径；其“本轮/当前/未编译”只适用于各自版本。Actions遵守[AGENTS.md](../../AGENTS.md)。
