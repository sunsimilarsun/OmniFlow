# Search 0.22.6-dev 本地构建与修正（2026-10-31）

本轮基于 `feature/search-u3-data-safety-regression-20261031` 的 `260ee886ae8bf93b280960ee7f5cabf8144efdc0`，包含 U1 紧凑来源管理、U2 分页/原子规则更新和 U3 数据安全改动。版本为 `0.22.6-dev+11`，包名 `dev.omniflow.search`，minSdk24 / targetSdk36。修正源码保存于独立 `codex/search-v0226-build-20261031` 分支，未合并 main。

## 本轮修正

1. 原 `NativePickedShortcutStore.add` 在不同 requestId 再次选择相同目标时，直接返回内存中的既有入口，遗漏了磁盘写入重试。如果之前提交结果不明确，不能把这个内存对象当成新的成功回执。现在所有新增/同请求重试/同目标去重路径统一经过写入边界，只有写入成功才返回 Entry；保留原 ID、名称和其他已保存条目。
2. 新增两项保存回执回归，用可控写入失败模拟“内存已更新、持久化未确认”，验证不同请求再次选择同一入口仍重新写入，以及同请求/同目标的写入失败不会被当成成功。测试不替代真实 Android SharedPreferences、Intent 往返或设备验收。
3. 修正 U3 合并测试的期望值：之前把完整旧列表再次拼入期望结果，错误期待重复来源。现在验证修改后的列表加新条目，并额外核对完整 ID 顺序。
4. 更新 U1 分页后的快捷入口调用断言，以及 U3 中曾要求去重路径直接返回的旧断言。没有跳过测试或删除身份/去重/数据保护断言。

## 实际验证

Windows 环境为 JDK17.0.20.1、Gradle8.13、AGP8.13.2、Kotlin2.3.0、Android SDK36。最终 `scripts/build_search.ps1`（JUnit、assembleDebug、lintDebug）用时 1m02s。

| 检查 | 结果 |
| --- | --- |
| 最终 Debug 构建 | PASS |
| 原生 JUnit | 83/83，0失败/错误/跳过 |
| Python 源码、集成及 U1/U2/U3 检查 | 51/51 |
| Lint | 0错误、32警告，未屏蔽 |
| APK身份、SDK、v2签名 | PASS，同此前本地 Debug 证书 |
| Main / Settings / Catalog 主题 | Frosted / SafePage / SafePage |
| 真机安装、覆盖升级、页面与数据安全矩阵 | NOT RUN，无连接ADB设备 |
| 根Flutter及其余八个应用 | NOT RUN |
| GitHub Actions | 未调用 |

首轮失败日志、JUnit XML 与后续成功结果均保留，没有把首轮 APK 生成当成所有检查通过。

## 产物与证据

文件 `OmniFlow-Search-0.22.6-dev-debug.apk`，1,375,502字节，SHA-256 为 `25622a3be4c5c32a4ef2ba2b17db0262a474152c8003f5f41c3ff9bc3156d7cf`。

本地交付目录：`D:/Android/Builds/OmniFlow-search-v0226-dev-20261031/`。最终提交和逐文件输入哈希以 `build-info.json` 为准；上传后的附件状态、大小、digest 由 `release-published-verified.json` 和 `delivery-verification.json` 记录。本地构建附件不是 Actions 工件。

仍需在设备上确认同签名覆盖升级、原规则/默认方式/快捷动作保留、分页/筛选/旋转、并发编辑、导入冲突、损坏规则隔离恢复、快捷方式选择与删除、权限撤销、输入法/深浅模式/性能。没有主动修改用户应用数据，也没有运行设备证据采集脚本。
