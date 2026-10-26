# OmniFlow Batch03：播放器增量候选实施记录

日期：2026-10-26。状态：**源码候选；未在本环境编译 Android APK、未做真机 PiP 或截图验收。**

## 1. 基线与证据

- 用户报告 Batch02 已在本地编译、测试成功，并部分上传 GitHub；本轮承接这一进展，不重新把旧任务标为未构建。
- 本轮实际读取分支 `build/batch02-v012-20261026`，固定提交 `80abf2e1a4c3c1f2a57f7aa21b4ce89b28dc99e5`，提交说明为 `build: publish Batch02 v0.12 candidate and compile fix`。
- 当次读取 main 仍为 `66184c2f1b784e837ea35faacae021dffb455ece`。新代码以 **80abf2e** 为固定审阅基线，不要求回退 main，也不覆盖尚未上传的本地改动。
- 未取得用户本地新增测试日志、所有未上传差异或完整运行环境；用户报告和本轮独立测试分开记录。
- 产品/UI 依据 v0.12 HTML 最后生效的播放器界面；实施依据 v3.0 的 B03-01 至 B03-05。HTML 本身是离线原型，其全屏和 PiP 模拟不是 Android 验收证据。

## 2. 本批范围

| 工作包 | 候选实现 | 验收边界 |
|---|---|---|
| B03-01 | applicationContext 的单一 PlaybackSessionOwner；唯一播放控件、进度、±10秒、倍速、音频焦点；Activity 保留/重建状态 | Kotlin 策略已测试；Android/Media3 类型与真实焦点待本地编译和必要回归 |
| B03-02 | 浏览器仅额外传 playlist token；40条、96KiB、12份、1小时的私有列表；sanitized headers；明确选择换源 | 不推定不同URL是相同媒体；不自动保留不同资源位置；列表丢失仍保留当前项 |
| B03-03 | 唯一下载入口和只读状态卡；真实 DownloadManager listener 与后台索引查询；原暂停/恢复/重试/保存接口 | 不改原DownloadId/CacheKey/持久目录；任务状态与播放缓冲区分；新接线未端到端复测 |
| B03-04 | 横/竖全屏调整窗口、方向和布局；视频 View 与 Player 不因模式另建；返回恢复 | 方向请求不保证被所有设备接受；多窗口、字体、字幕布局待验证 |
| B03-05 | API26+真实 PiP、实际回调、私有 immutable PendingIntent、令牌校验、局部深色弹层 | 无悬浮窗权限；无假小窗；系统拒绝则返回原状态；真机进入/退出/关闭未测试 |

五项按钮顺序固定为：**全屏、列表、下载、竖屏全屏、画中画**。全屏中的列表入口只在全屏控制层出现，普通页不增加重复入口。

## 3. 生命周期与并发约束

1. 创建一个 Player，会话仅被 MediaPlayerActivity 持有；没有新增后台音频服务。
2. Activity 配置重建优先保留 owner；真实退出释放 player/listener/surface。进程死亡后按 Bundle 恢复选项、进度、倍速与暂停意图，不承诺对象跨进程存活。
3. 普通不可见时暂停；PiP 由真实回调决定是否继续。没有在 onPause 无条件暂停。关闭播放不会调用暂停/删除下载。
4. 换源准备和下载索引查询带代际检查；关闭页面或换源后，旧结果不能提交。准备状态、用户想播放、实际播放、错误、缓冲分别表示。
5. 直播或未知时长不伪造总时长和可拖动进度。安全 seek 做范围和溢出处理。
6. 离线入口先核对完成记录，严格离线工厂失败立即报错，不进入网络 fallback。普通在线播放缓存失败保留既有可解释的直连行为；不会默默切到另一条资源。
7. 保存操作沿用原 pending guard、配额保护、通知权限和 sanitized UA/Referer。重复保存返回原任务状态，不创建另一套下载系统。
8. 用户开始保存后，等真实任务出现才切到对应持久缓存读路径，保持播放位置/倍速；不同URL的原下载仍独立。
9. 不在普通日志、Toast、标题或列表中暴露完整签名 URL、Cookie、Authorization 或异常消息中的地址。列表可显示主机/格式/序号，不臆测清晰度。

## 4. 构建接线与保护

- Bash 和 PowerShell 都同步新增 Kotlin 与测试文件；两个入口均调用 `scripts/patch_player_host.py`。
- Host 修改仅增加 Player 的 PiP/configChanges 与私有 receiver；保留原 theme、下载 service、权限、Router 声明及其他配置。
- 非私有 Player、重复声明、不安全 receiver、异常 XML 或表达式会拒绝写入；重复执行稳定。
- 原媒体结构检查只迁移已经改变的职责位置：Activity → owner / projection。原缓存大小、LRU、持久缓存身份、HLS、通知、退出不取消下载等安全断言继续保留。
- 不修改 pubspec、Media3 1.9.4 依赖、原持久下载源码、缓存 schema、Router、RSS 或邮箱清理实现。

## 5. 本轮实际检查

| 检查 | 实际结果 |
|---|---|
| 纯 Kotlin 播放策略 | 50 个场景编译执行通过；生成1个JUnit wrapper复用同一检查；不是50项Android测试 |
| Host行为 + 播放器结构检查 | 36项Python通过，其中22项Host行为、14项结构检查 |
| 增量应用器 | 16项Python临时Git夹具通过；不冒充真实OmniFlow工作树应用 |
| Kotlin语法解析 | 10份 Kotlin 文件通过真实PSI解析；不解析Android/Media3符号，不代表类型编译 |
| 新版 APK / Flutter / Gradle / Windows PowerShell调用链 | 未执行 |
| 用户已编译 Batch02 | 作为用户报告保留，不转记为本次新增代码的测试通过 |

日志位于包的 `evidence/`。测试源码全部随包提供。测试结果仅对交付字节有效。

## 6. 本轮尚未验证与已知限制

- 所有新增 Android API 调用、Media3 API 类型兼容、Manifest 合并和打包仍需用户既有本地工具链验证。
- 真机的普通/横屏/竖屏/PiP转场、系统关闭小窗、焦点竞争、屏幕关闭、多窗口、旋转中弹层与字体1.3/1.5需定向检查。
- 没有建立 MediaSessionService，仍不承诺普通后台持续音频。
- 下载“完成”只表示索引状态；页面明确说明实际播放时校验缓存，不能因此声称已证明物理断网可播。
- UI 已按原型结构与颜色写实现，但未生成真实 Android 截图，不能称像素一致性通过。
- 本轮不改 Home、内容库、信息中心2.0、AI、任务与插件的既有进度。它们仍按v3.0后续工作包推进。

## 7. 交付方式

这是 **80abf2e 后的增量补丁**，不是新一份从66184c2起步的累积包。只读预检后，在新worktree中应用。默认阻止原工作区脏状态、触及文件与固定审阅版本不一致、路径冲突、上下文歧义和payload校验失败；不自动reset、stash、commit、push或merge。

如果本地有未上传的同文件改动，应用器应停止。保留本地修复后按实际差异人工合并，不用回退或强覆盖让脚本通过。

## 8. 参考资料

- 固定代码基线：https://github.com/sunsimilarsun/OmniFlow/commit/80abf2e1a4c3c1f2a57f7aa21b4ce89b28dc99e5
- 项目上传：`OmniFlow_UI_Demo_v0.12_Floating_Search.html`，播放器生成函数和最终覆盖CSS。
- 项目上传：`OmniFlow_v0.12_全量实施计划与技术规格_v3.0_20261026.md`，第7章、B03-01～B03-05。
- Android PiP：https://developer.android.com/develop/ui/views/picture-in-picture
- Media3播放器：https://developer.android.com/media/media3/exoplayer/hello-world
- Media3下载：https://developer.android.com/media/media3/exoplayer/downloading-media

本轮没有修改用户电脑工作树、推送GitHub、操作设备或生成APK。
