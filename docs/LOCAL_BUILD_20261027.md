# 2026-10-27 全功能集成本地构建

本次用户明确要求本地编译，不使用 GitHub Actions。基线为 main 的
`0503cb19d44deefa5160742335c2dc7d23188647`（PR #71）。

## 构建结果

- Flutter 3.35.7 / Dart 3.9.2、JDK 17.0.20.1、既有 Android SDK。
- Windows PowerShell bootstrap 成功，Room Gradle 补丁重复检查无漂移。
- `flutter analyze --no-pub --no-fatal-infos` 通过：0 error、0 warning、18 info。
- `flutter build apk --debug --no-pub` 成功。
- Room KAPT 实际生成的 schema v2 JSON 随本次修复保存，未手写 identity hash。
- APK、SHA-256、签名检查和源码提交信息保存在本机交付目录
  `D:/Android/Builds/OmniFlow-latest-20261027/`。

## 构建修复

- 修复 Action Hub 损坏的日期正则及类尾部重复代码，保留现行日历和时区校验。
- 修复内容库空状态括号、动态列表尾部误用 const、JSON 路径字符串和 HTTP client cascade。
- 修复动作目标接口调用，并按参数字段区分模型返回值的字符串与整数类型。
- 延迟创建 AI 历史存储，避免未使用 AI 的动作页面在初始化阶段访问偏好插件。
- 修复 Android 异常导入、Toast 上下文、用户脚本 MIME 空值处理、音频布局参数、后台播放回调变量遮蔽。
- Room Host 补丁规范化 CRLF 后再校验托管块，避免 Windows 重复执行时误报被修改。

## 验证边界

最终定向复测通过：后台音频 Python 21 项、用户脚本 Python 6 项、动作 Host
Python 4 项、Action Core 与 AI 历史 Flutter 合计 10 项。

全套自动测试没有达到通过状态：初跑 Python 337 项中有 6 项失败、8 项平台跳过；
Room CRLF 修复后该模块定向复测由 3 项失败减为 2 项失败。Flutter 初跑有
14 项失败，AI 聊天界面测试等待未完成后终止；后续定向修复及复测不能替代完整套件通过。
仍存在测试夹具/滚动定位、时间精度与时区比较、Host 补丁契约等待处理项。
完整原始日志与定向复测日志均在交付目录保留。

本次没有安装手机、清除用户数据或进行真机、升级、Room v1→v2 迁移验收。
Debug APK 编译成功不表示所有功能完成验收或正式发布。

## 分支清理

远端 17 个 head 已确认是 main 的祖先，使用精确 SHA lease 的原子 push 删除。
保留 main 与 `integration/replan-r1-20261027`：后者是 PR #64 的被后继实现替代方案，
并非 main 的 Git 祖先，因此没有按“删除已合并分支”的授权删除。
原工作目录的未提交改动保留，构建在独立 worktree 完成。
