# OmniFlow R3 统一源码集成与集中验收候选

> 后续执行补充：已完成全远端分支祖先核对、补入 R1 分享入口并在 Windows 本地编译 Debug APK。详见 [本地构建记录](R3_LOCAL_BUILD_20261027.md)。下文保留原源码集成轮次的验收边界；尚未进行手机安装和完整设备验收。

2026-10-27 · [Draft PR #91](https://github.com/sunsimilarsun/OmniFlow/pull/91)

## 正式状态

- main 尚未包含 R2/R3 功能候选；R2 基线 PR #83 同样未通过整仓构建/实机验收。
- 本集成保留 PR #84–#90 Git 祖先关系和原功能分支，完成源码层的 7 个 R3 模块汇合。
- **用户要求先实现所有功能，最后统一测试；本次没有运行 Python、Flutter、Kotlin、Room、Gradle、Android 构建或实机测试。**
- 当前状态是“待完整检验的集成候选”，不是稳定发布版或可覆盖安装 APK。

## 本次覆盖的真实目标

| 功能目标 | 源码路径/事实 | 验收状态 |
| --- | --- | --- |
| 统一安装应用搜索（汉字、拼音、首字母、包名） | 原 NativeAppNameMatcher + NativeLocalSearch，真实 Launcher 枚举 | 未实机 |
| 真实 B05 保存内容全文搜索 | ContentRepository + CjkTokenCodec + Room FTS4 | 未 Room 验证 |
| 备忘录搜索与详情 | note 格式/归档 + 最近 120 条标题标签拼音候选，原 B05 itemId | 未实机 |
| 待办标题搜索与详情 | TodoStore 原 SQLite，参数化 title LIKE + 最近 160 条标题拼音候选，原任务 UUID | 未实机 |
| 备忘录 Markdown/纯文本编辑 | #84 + #86 共享原 B05 内容存储和 NotesPage | 未 Flutter 验证 |
| Documents SAF 文件管理 | #87 DocumentsWorkspace 与用户主动授权目录 | 未设备验收 |
| AI 动作/日程草稿 | #85 来源可追溯 AI 处理模块 | 未集成运行验证 |
| Home 焦点卡片 | #88 快照/布局扩展，复用 HomeStore | 未设备验收 |
| 可切换搜索范围与结果分组 | native Router + Dart 搜索设置；旧配置保留 | 未真实中文 IME 验证 |

## 集中验收建议顺序（仅清单，无执行记录）

1. 基线核验：远端 R2/R3 SHA、Git 祖先、独立工作树、AGENTS.md、源分支保留、构建工具和 Runner。
2. 主机自举：`bash scripts/bootstrap.sh` 与 PowerShell `scripts/bootstrap.ps1` 同配置等效，运行 Room/Todo/Documents/Action/Media Manifest patcher 且检查二次应用幂等。
3. Dart 依赖：从真实 pubspec 解析 `flutter_markdown_plus`，生成/审阅并提交对应 `pubspec.lock`；Flutter analyze/test 逐项修复。
4. 原生数据：Room v1→v2→v3 实际迁移及生成 schema 3.json；TodoStore v1 本机保存、重启、旧数据保护；B05 CAS/FTS/归档/Markdown 迁移。
5. Android 测试：安装已存在的微信/QQ 等应用时搜索 `微信`、`weixin`、`wei xin`、`wx`、`ｑｑ`、包名；无此 App/可见性不足/Android 旧版本情况应有真实降级；不得填假结果。
6. 内容/待办：B05 标题/正文/标签与有界拼音差异；真实待办标题/拼音、点击对应 ID、完成/删除/撤销、历史、提醒通知和授权；开关关闭时无跨域读取。
7. 导航：冷/热 Flutter Workspace、快速切换结果/重复 Intent、中文输入法 composing、搜索结果高度与真实 IME、Back 行为不跳另一来源。
8. 文件与 Home：Documents tree 选择、撤权、文件冲突、Markdown/TXT 输出及原始数据不删除；Home Focus 显示数据与更新；AI 来源交互和 R2 Media3/浏览器/RSS 回归。
9. Debug APK：留存完整命令/日志、编译成功工件、签名兼容的用户数据覆盖安装、冷启动/内存与权限；通过后才由总控移除 Draft 与计划合并。

## 开放缺口（目前不能认定已通过）

- Room v3 schema 3.json 尚待编译生成、`pubspec.lock` 尚待依赖解析刷新。
- 待办拼音为最近最多 160 条候选，不承诺全库任意拼音覆盖；备忘最多 120 条标题标签候选，B05 全文仍由 FTS 检索。
- Android ICU 的多音字/繁简/同音词不完备，API24—28 拼音能力有限。
- SAF 目录必须实际获得用户授权；不能等同于自动创建 Documents 下的默认目录。
- App/联系人/日历系统可见范围、OS 权限和第三方 App 私有数据均受 Android 限制，不以广泛权限规避。
- R2 验收未完成，不可单凭 R3 PR 可合并性将候选覆盖 main。

[模块级持久交接](dev_handoffs/15_r3_integration.md)
