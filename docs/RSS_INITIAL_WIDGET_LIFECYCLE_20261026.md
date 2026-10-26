# RSS 首次进入 Widget 生命周期排查（2026-10-26）

状态：**候选修复；未运行 Flutter SDK / 真机验证；不能声称已消除全部断言**。

## 用户复现现象
第一次进入 RSS 时看到 `framework.dart: _dependents.isEmpty`，稍后 RSS 内容仍可出现。该断言出现在 `InheritedElement` 卸载阶段，可能是更早的 Widget 构建异常的连锁结果。需要找到日志中**第一条异常**而不是只看最后一条断言。

## 源码核对与修正
1. 旧 `MaterialApp.initialRoute: '/info'` 会被 Flutter 默认 Navigator 解释为 `['/', '/info']`。这样打开 RSS 时隐藏的设置页也被创建，并并行进行规则、键盘偏好等初始化，增加初次页面构建竞争与不必要工作。改为根据原生传来的 `getWorkspaceDestination` 直接选择单一根页面、显式 `initialRoute: '/'`；新增显式 `/settings`，从原生“设置”指令切换时清理旧根路由，防止直接从 RSS 启动时 `popUntil(isFirst)` 返回 RSS。
2. RSS 文件夹筛选中 `DropdownButtonFormField` 的 `value` 是初始值语义。旧实现仅在 `setState` 中替换 `_selectedFolder`，但 FormField 的内部状态不一定同步。改为 `initialValue` + `ValueKey(_selectedFolder)`，动态文件夹切换时重建表单字段，并使用 `isExpanded` 降低长文件夹名的溢出风险。
3. 增加 `test/rss_initial_lifecycle_test.dart`：模拟已有缓存 RSS 直接冷启动、标记已读、销毁并重进、切至设置，以及文件夹筛选切换；测试使用本地 SharedPreferences 假数据，不请求网络。
4. 保留 PR #40 的 `DialogRoute.completed` 后释放 TextEditingController 修复，未修改订阅解析、缓存、已读格式与媒体代码。

> 这两个问题是实际可核对的路由冗余 / 状态同步问题，但不能在未收到最初构建异常栈、未复测真机前证明其中之一就是原始 `_dependents.isEmpty` 的唯一根因。

## 验证方法
- `flutter test test/rss_initial_lifecycle_test.dart -r expanded`
- `flutter test test/dialog_lifecycle_test.dart -r expanded`
- `flutter test && flutter analyze --no-fatal-infos`
- 编译 Debug APK，真机覆盖：安装升级保留已有 RSS 数据；从 HOME 首次点 RSS / 设置进入 RSS；反复进出；首次缓存命中 / 缓存过期刷新；切换订阅文件夹；键盘收起时操作；退出再进；邮件与规则设置入口回归。

建议日志：`adb logcat -v time | grep -i -E 'EXCEPTION CAUGHT|relevant error-causing widget|_dependents.isEmpty|FlutterError|E/flutter'`。
Windows PowerShell 可先用 `adb logcat -v time > rss-first-open.log` 保存全量日志，再搜索第一处 `EXCEPTION CAUGHT`。

## 风险和遗留问题
- 修改了 Flutter Workspace 的初始路由栈：从原生请求“设置”必须明确跳转 `/settings`，不能再直接 pop 到根。
- 仍可能存在其它未报告的 Widget 构建异常（尤其是特定 ROM 字体缩放 / 极窄屏布局、第三方初始状态）。
- 没有在 Flutter SDK / Android 真机验证前，不将此 PR 标记为 ready 或 merge。
