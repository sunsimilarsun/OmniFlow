# Search 独立 APK P0 首批源码交接（2026-10-30）

> 后续执行：独立 Search 已在 Windows 完成本地编译、API 兼容检查修复和验包，见 [本地构建报告](SEARCH_LOCAL_BUILD_20261030.md)。下文 SOURCE_ONLY 和未构建说明保留首次源码交接时的历史状态，不代表后续验证结果；设备验收仍未执行。

**范围：** 仅 OmniFlow Search。其他八个 APK 不参与本轮构建。  
**源码基线：** main Core 14 \`44bedd802663dfa4af48752bff594ad051cf113e\`。  
**开发分支：** \`feature/search-independent-apk-p0-20261030\`。  
**身份：** \`dev.omniflow.search\`；Kotlin 生产类临时保留原包 \`dev.omniflow.omniflow\`（不等于旧 Core 的安装身份）。  
**GitHub Actions：** 未触发；本轮没有获得对 Actions 的明确授权。

## 已提交的真实源代码

- \`apps/search/\`：独立 Android Gradle 工程，独立 Manifest、SearchMainActivity、SearchSettingsActivity。未接入原根目录的 Flutter bootstrap。
- \`SearchMainActivity\`：复用 Core14 \`FloatingSearchPanel\` 原生玻璃搜索 UI；持有输入、防抖、取消旧请求、来源栏、本机混合结果、网页结果和选择目标后的显式跳转。
- \`NativeLocalSearch\`：从 Core14 迁入后删除同进程 Todo/Notes/Core Workspace 业务端口。保留应用/Shortcut/联系人/日程/系统设置/计算查询及执行时重验。
- \`NativeRouteStore\`：更换为 Search 自有 \`search_rules_v1\` SharedPreferences。支持规则加载、JSON 校验、保存、导入/导出、别名和安全 URL 编码。不读取旧 Core 的 Flutter DataStore。
- \`SearchSettingsActivity\`：原生来源 CRUD、默认来源、启停、别名、HTTP(S) URL 模板、公开 Activity 快捷入口、联系人/日程按需授权、来源名称显示和主题设置。
- \`NativeShortcutSearch\`：完整保留 Android Shortcut Host 资格判定；没有宿主资格时不假装读到所有其他启动器的 Shortcuts。
- \`SearchQueryParser\` 和 \`UnifiedSearchRanking\`：从 2026-10-30 Search P0 候选分支复用的纯 Kotlin 解析/排序组件，当前 Search Activity 已接线。
- 本地入口脚本：\`scripts/build_search.sh\` 和 \`scripts/build_search.ps1\`。
- 纯策略 JUnit 回归测试和 \`tools/test_search_independent_boundary.py\`。

## 首批可用范围与尚缺内容

| 能力 | 本轮代码 | 尚需验证/完善 |
|---|---|---|
| 独立包名与应用启动 | Manifest + 原生 Activity 已写 | Gradle 编译、签名、真机安装 |
| Core14 玻璃 UI | 已迁入并绑定原生查询 | Android 12/15/16 真机 blur、IME 和大字体 |
| 应用名称/包名/可用拼音搜索 | Core14 查询引擎迁入 | Android 24–36 真机枚举、缓存刷新 |
| Shortcut 查询 | Core14 系统 API 迁入 | Host 资格有/无时实际结果验证 |
| 联系人和日程 | 系统 Provider/按需授权已接线 | 权限撤销、无号码联系人、系统 Provider 失败 |
| 搜索规则 CRUD/JSON | Search 独立存储与原生设置已写 | 用户导入、覆盖、损坏文件、重启恢复 |
| 中文分词/多关键词 | 查询解析/混合候选/排序初版已接线 | CJK 分词精度、长查询、多音字、性能 |
| 系统设置与计算 | 原生引擎迁入 | 真实设备可启动的 Settings Action |
| App 内部搜索 | 未实现 | P1；仅使用公开 Intent/Deep Link |
| Notes/Todo/RSS 跨 APK 搜索 | 未实现 | P1；目标 APK Provider 协议仍须冻结 |
| 扫码、屏幕 OCR、多级选择 | 未实现 | P1/P2，用户触发并遵循系统权限 |
| AI 按钮 | 目前隐藏，不发送数据 | P1；待独立 AI APK 合同完成 |

**构建证据等级：SOURCE_ONLY。** 当前执行环境没有 Android SDK 与 Gradle 8.13，未进行 APK/Gradle/设备实测。任何静态边界检查都不等于 Android 编译完成。

## 构建环境与执行（需要 Windows Android 开发环境）

1. 安装 Android SDK API 36、Android SDK Build Tools 以及 JDK 17。
2. 安装 Gradle 8.13（本工程记录了 wrapper distribution URL，但没有提交 Gradle Wrapper JAR）。
3. 仓库根目录 PowerShell：\`powershell -File scripts/build_search.ps1\`。
4. Linux：\`bash scripts/build_search.sh\`。
5. 编译目标：\`apps/search/app/build/outputs/apk/debug/app-debug.apk\`。
6. 只在成功生成 APK 后才计算 SHA-256、核对 packageName、签名和 APK 内部业务类；真机检查单独记录。
7. 没有明确用户授权，不通过 GitHub Actions 构建；不创建 PR，不合 main。

## P0 退出门槛

- Search 新包名能够与 Core14 同时安装，并在卸载 Core14 后独立启动。
- 不需要 Browser/Media/Notes/Todo/RSS/AI/Home/Actions，应用/规则/本机查询仍可使用。
- 真机完成应用、Shortcut、联系人/日程（授权/拒绝/撤权）、计算、设置和网页跳转测试。
- 搜索规则可以新建、编辑、停用、删除、导出、导入且进程重启后仍保存。
- 没有 FlutterEngine、Core MainActivity、ZIP 宿主、Media3、Notes/Todo/RSS 业务类进入 Search APK。
- UI 帧、输入法、系统窗口模糊和低内存恢复在目标 Android 版本有测试记录。

## 真实风险与下轮实施顺序

1. 当前新增 Gradle 工程尚未在设备和 SDK 环境执行；**先编译并修正真实 Kotlin/Gradle 错误**，不能把源码静态审查当成 P0 完工。
2. Search 项目的应用名/包名/拼音搜索优先复用已有引擎，但多关键词和 CJK 分词仍须准确性、性能专门测试。
3. 本机 Shortcut Host 资格没有公开的普通运行时权限；需要真实测试不同系统角色，保留手动快捷入口。
4. 旧 UI 的 Flutter 配置已被原生设置替换；图标包的完整选择器和新手引导仍应后续补齐。
5. 独立 Browser/Open URL 的特定 App 交接仍须 P1 版本化合同；当前优先提供系统浏览器用户明确选择入口。
