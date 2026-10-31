# Search 0.22.0-dev 本地构建与交付（2026-10-31）

已在 Windows 对 `b1aceac32aac312853b1aad9477cc6cfc7a81a46` 实际完成独立 Search 本地 Debug 构建。版本为 `0.22.0-dev+5`，包名 `dev.omniflow.search`，minSdk24 / targetSdk36。设备验收未执行。

## 实际结果

环境为 JDK17.0.20.1、Gradle8.13、AGP8.13.2、Kotlin2.3.0、SDK36。`scripts/build_search.ps1` 执行 `testDebugUnitTest`、`assembleDebug`、`lintDebug`，1m55s 成功。

| 检查 | 结果 |
| --- | --- |
| 原生 JUnit | 56/56，0失败/错误/跳过 |
| Python 独立边界及 v0.22 集成 | 12/12 |
| Android Lint | 0错误、20警告，未屏蔽 |
| APK v2签名、身份及版本 | PASS |
| DEX/资源隔离 | PASS，1391定义类，无 Flutter/旧Core宿主/其他业务/测试JSON实现 |
| 构建输入 | 43文件逐一与源码提交匹配 |
| 真机/模拟器安装、覆盖升级和功能 | NOT RUN，无ADB设备 |
| 根Flutter及其他八应用 | NOT RUN |
| GitHub Actions | 未调用 |

保留 v0.21 的默认方式和 Dock 直接搜索，整合一键目录、公开 ACTION_SEARCH 扫描、ACTION_CREATE_SHORTCUT 选择/确认/保存/检索、中文联系人有界查询与已选快捷方式存储损坏提示。第三方协议和 Shortcut Host 资格依赖真实设备与目标 App，不能由单元测试推导可用。

## APK与来源

`OmniFlow-Search-0.22.0-dev-debug.apk`，1,101,541字节；SHA-256 为 `121fad5ed01474cfcdcdc14f8b15a7aeceb4731ebecdc33b696ee08fef1fb7ce`。

沿用本地 Debug 证书 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`，不是生产发行签名。APK与 `.sha256`、`build-info.json`、本地说明和签名报告发布为[测试预发布](https://github.com/sunsimilarsun/OmniFlow/releases/tag/omniflow-search-v022-dev-20261031-b1aceac3)。附件来自本地构建，不是 Actions 工件。

证据目录为 `D:/Android/Builds/OmniFlow-search-v022-dev-20261031-b1aceac3/`，含构建、JUnit、Python、Lint、签名、DEX、逐文件哈希及发布/合并/清理核验记录。构建时的 `build-info.json` 保留原始提交和状态，后续上传/合并结果另记，不能把旧测试写成重新执行。

## 主线整合

主线 `408054dd` 与候选已继承的 `531abcef` 完整代码树一致，主线采用压缩合并因而没有相同历史。用正常双亲合并接入主线历史，四处冲突保留已编译候选实现；合并后的完整树经校验与 `b1aceac3` 一致，再仅更新本构建报告及文档入口。正式合并不得覆盖或丢弃其他分支的独有功能。

实际联系人/日程 Provider、权限撤销、第三方搜索/快捷方式往返、旋转和进程恢复、输入法、模糊、大字体、性能及不同 ROM 尚未验收。
