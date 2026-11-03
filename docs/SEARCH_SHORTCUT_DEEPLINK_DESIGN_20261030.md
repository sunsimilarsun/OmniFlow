# OmniFlow Search · 自定义快捷入口（Deep Link / Activity / App Shortcuts）补充设计

**日期：** 2026-10-30
**实施分支：** feature/search-deeplink-shortcuts-20261030
**基线：** main 68372262d2aa4b8ad1d20657db3f138ad93e60b2（独立 Search 已合入 main）
**范围：** 仅 Search，其他八个 APK 保持接口约定
**状态：** 代码与测试源码已提交；本分支尚未执行 Android 编译/真机验收

v0.25.3 已将此分支的自定义链接接入紧凑首页和完整快捷目录。下文记录原分支的设计和验收清单。当前 Dock 仅放置可提交关键词的搜索来源。

## 1. 功能对齐与边界

本功能借鉴 SearchEVO 中“用户配置快捷入口、通过搜索结果或底栏直接打开”的交互思路；不宣称已取得 SearchEVO 的内部源码。

| 类型 | 内部标记 | 触发方式 | 条件 |
|---|---|---|---|
| 网页搜索 | actionType=url | HTTP(S) 搜索模板含 {query} | 用户主动提交 |
| 自定义 Activity | actionType=activity | 指定包名与公开 Activity | 系统允许从外部启动 |
| 自定义 Deep Link | actionType=deepLink | 指定目标 App + ACTION_VIEW + BROWSABLE | 目标 App 声明可处理 URI |
| Android App Shortcuts | 系统 Shortcut ID | LauncherApps.startShortcut | 系统 Shortcut Host 资格 |

## 2. 规则字段与体验

配置沿用 Search 的稳定字段：id、name、alias、actionType、mode、packageName、targetClass、urlTemplate、enabled、iconKey。三种自定义类型在同一 Search 规则仓库存储，可编辑、禁用、删除、导入和导出。

Deep Link 必须满足：

- 绑定明确的 packageName，mode 固定为 specifiedApp。
- 不允许填写目标 Activity 类名，也不尝试启动非公开组件。
- 可使用固定 URI 或带 {query} 的模板。用户输入替换时按 UTF-8 query component 编码。
- 静态入口：用户点击搜索结果/来源 Dock 后直接请求目标 App 打开。
- 模板入口：点击结果/来源 Dock 时先显示关键词输入弹窗；输入阶段绝不自动打开。
- 输入别名再明确按搜索键时，才执行对应配置，不推断未知私有协议。
- 不把快捷入口设为默认网页搜索来源。
- 规则修改、停用、目标包变更之后，旧搜索结果必须拒绝启动。

**示例格式（不保证具体 App 版本支持）：**

    名称：工作笔记
    actionType：deepLink
    packageName：md.obsidian
    urlTemplate：obsidian://open?vault={query}

不要为微信扫一扫、支付宝付款码填写未经当前版本实测的“万能私有 URI”。这些入口可由用户根据目标 App 的已公开文档自行配置。

## 3. 安全规则

- 禁止 file、content、javascript、data、intent、shell、android-app、tel、sms、mailto、geo、market、blob 等危险或系统敏感 Scheme。
- 拒绝 URI 中的账户信息、敏感 query/fragment 参数（access_token、Authorization、Cookie 等）及疑似凭据。
- Deep Link 使用 package-limited ACTION_VIEW + CATEGORY_BROWSABLE。不可处理时准确报错；绝不自动转给其他 App 或网页。
- 不在启动前扫描全部安装包，不申请 QUERY_ALL_PACKAGES，不要求默认桌面。
- Android 接受启动请求不表示应用内部搜索、支付、扫码等业务已经完成。
- 系统 App Shortcuts 仍由 LauncherApps 按宿主资格独立访问；自定义 Deep Link 不借助无障碍模拟点击。

## 4. 实现文件与测试

- RouterOpenConfig.kt：深链 schema、危险 Scheme 和凭据拒绝
- NativeRouteStore.kt：静态及模板 URI 规则校验与解析
- NativeRouteDispatch.kt：限定目标包的 ACTION_VIEW/BROWSABLE
- NativeLocalSearch.kt：Deep Link 搜索结果和目标变化时的拒绝
- SearchSettingsActivity.kt：三种规则的创建、编辑、删除、启停，并提供可搜索的已安装应用包名选择器
- SearchMainActivity.kt：来源 Dock、结果卡、参数输入弹窗
- SearchDeepLinkShortcutTest.kt：9 个 JUnit 测试方法，覆盖有效/无效/变更后的快捷方式

## 5. 验收矩阵

- [ ] JUnit：静态链接、动态链接、URL 编码、规则拒绝、旧卡防串线及 Activity/网页回归
- [ ] Search 独立 APK：Gradle testDebugUnitTest、assembleDebug、lintDebug
- [ ] 设备：有公开 Deep Link 的真实 App 能打开；未安装/失效/禁用明确失败
- [ ] 设备：普通系统 Shortcut Host 资格缺失时手动入口仍工作
- [ ] 设备：用户输入时不自动执行，点击动态入口要求显式补词
- [ ] 设备：修改/删除来源并从搜索旧结果点击，不能打开替换后的目标
- [ ] 设备：Android 24、29、31、35/36 核心行为与权限不发生退化

参考：Android Developers《Create deep links》《Fulfill common use cases while having limited package visibility》。
