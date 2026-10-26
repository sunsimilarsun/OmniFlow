# B05-01b.1：内容子包 Host 同步实施记录

日期：2026-10-26。基线：`9b4e066ddbc6d9d2f532dc58d7d08bdebf2f33ec`（PR #51）。
状态：Host 源码接线候选；不是 B05-01b 全部完成，不是 Room 已接入。

## 1. 本轮实际处理的缺口

两份现有 bootstrap 逐文件复制根目录 Kotlin 源码，没有将 `native/android/content` 子包和内容契约测试送入生成的 Android Host。仓库里存在源码、纯 JVM 检查通过，不等于 Android 编译会包含它们。

新增 `scripts/sync_content_sources.py`，并在 Bash / PowerShell 原有流程中接入：复制根目录文件前只读预检；原 Host 处理完成后显式同步。Manifest、Player/Home 迁移脚本、Media3 依赖、旧邮箱清理以及原生源文件原有顺序不改写。PowerShell 保留 UTF-8 BOM。

## 2. 唯一新增映射

| 来源 | 生成目标 | 规则 |
|---|---|---|
| `native/android/content/**/*.kt` | `android/app/src/main/kotlin/dev/omniflow/omniflow/content/` | 保留子目录，校验 package 和路径对应 |
| `native/android/test/ContentContractChecks.kt`、`ContentContractTest.kt` | `android/app/src/test/kotlin/dev/omniflow/omniflow/content/` | 显式测试名单，绝不复制到 main |
| `native/android/content/schema/*.sql`、`*.json` | 不复制 | 仍是审查/测试资料，不伪装成生产 Room migration |

首轮实际同步 2 个生产文件和 2 个测试文件。尚未添加 Room entities、DAO、Repository、Bridge 或初始化入口。

同步器只管理 content 子树，不是对所有既有 root-source 复制逻辑的全面重写。脚本预检失败会阻止后续复制，但不承诺其他进程在同一时间修改工作树也能原子回滚。

## 3. 兼容保护

- 默认仅报告计划，不写文件；`--check` 在存在漂移时退出码 3，异常退出码 2。
- 首次已有目标只有与来源字节完全一致才能接管；已有未登记改动不覆盖。
- `android/.omniflow/content-sources-v1.json` 记录该工具拥有的生成文件及 SHA-256。
- 后续只覆盖仍与上次同步哈希一致的文件。未知 Kotlin/Java、旧的平铺重复测试、包名不匹配、大小写冲突、危险路径、符号链接、硬链接目标等情况停止。
- 逐文件暂存、flush/fsync、替换，最后记录清单；不是整个 Android 目录的原子事务。模拟复制中断和清单中断后重跑通过。
- 不自动删除文件。来源删除/重命名会停止，要求审阅准确的陈旧路径，避免旧类无提示继续参与编译。
- 并发锁不自动抢占；进程被强制终止可能留下锁，确认无写进程后再处理，不自动扫除未知文件。
- 不读应用数据库、RSS、路由配置、媒体索引或设备数据。

## 4. 工具链清单，不猜版本

新增 `tools/content_toolchain_report.py`。只读生成 Host 的 Gradle 配置及 wrapper 声明，输出文件指纹、明确的 AGP/Kotlin/KSP/Room 版本字面值和 SDK 整数字面值。多值报告 ambiguous；版本目录、变量、Flutter 委托值报告 unresolved。

不导出文件全文、仓库地址、`local.properties`、签名配置或环境变量；不执行 Gradle、Flutter，不安装或升级任何依赖。输出不是兼容性判定，也不能证明声明的工具已经安装。

本环境没有 Flutter / Android SDK / 生成的真实 Gradle 工程，不能完成下一步的 Room/KSP 版本锁定和空库 Android 编译。工具链测试里的版本字符串只是测试输入，不是本项目依赖选型。继续保留原依赖，不用估计值写入生产配置。

## 5. 本轮实际验证

在局部源码测试目录执行，未冒充完整仓库构建：

| 检查 | 结果 |
|---|---|
| 新增同步器文件系统用例 | 40 通过 |
| 新增工具链清单用例 | 12 通过 |
| 新增 bootstrap 接线/隔离执行用例 | 5 通过，1 Windows PowerShell 实际执行用例跳过 |
| 既有宿主 SQLite 内容契约 | 40 重新执行通过 |
| Python 合计 | 98 项登记，97 通过，1 跳过 |
| 内容契约纯 Kotlin | 原来源和实际同步后的 main/test 路径分别编译执行；同一组 90 场景通过，不重复计数为 180 |
| 编码向量 | 11 组与既有 JSON 夹具一致 |
| Bash | 语法通过；抽取真实新增预检命令验证失败退出；未运行完整 Flutter bootstrap |
| Android / Room / APK / 实机 | 未执行 |

环境为 kotlinc-jvm 1.9.0、JRE 21（详细值见 evidence），不是用户 Android 构建环境的 JDK 17。本轮读取到 #50 的 Actions run `40342391435` Android job 失败，steps 为空；它不能提供源码编译结果，本轮未重新核验其账务原因。

## 6. 本地复跑

已存在 Host 时，先独立只读检查：

```powershell
python scripts/sync_content_sources.py --project .
python tools/content_toolchain_report.py --project .
python -m unittest discover -s tools -p "test_content_*.py" -v
python tools/run_content_contract_smoke.py
```

正常 bootstrap 已接入同步，不需要重复应用旧 ZIP。需要单独同步时使用 `--apply`，之后用 `--check` 核验。Windows 上新增 PowerShell 用例要求真正执行；当前 Linux 的跳过不能转记为 Windows 通过。

对完整 Android 验证，继续使用既有工具链执行 `scripts/bootstrap.ps1`、适用 Flutter 检查、`:app:testDebugUnitTest`、`flutter build apk --debug`。遇到本地未提交/未上传改动先比较，不 reset、清数据或重装环境。

## 7. 下一步与未完成项

1. 取得实际生成的 Gradle/Kotlin/JDK/SDK 证据，解决 Player/Home 的 Android 类型与 Manifest 验证门槛。
2. 锁定经过验证的 Room/KSP 版本，先空数据库编译，再增加实体、DAO、事务仓库和版本化桥接。
3. 数据层可验证后才接真实采集与内容库 UI；正文范围、中文索引、备份继续沿用原规格。

本轮不修改播放器/桌面运行时代码，不新增 UI、AI、卡片或邮箱，不更换 v0.12 基准、不覆盖 main 上的 v0.13 Demo。v0.13 差异审阅尚未在本轮完成。
