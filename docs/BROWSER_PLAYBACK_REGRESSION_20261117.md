# Browser / Media 0.5.2 播放回归修正

用户安装 Browser 0.5.1 / 13 与 Media 0.5.1 / 11 后报告同页出现两个视频条目，且以前可播的资源现在失败。USB 实测确认两款安装版本；本轮在独立分支修复，不变更 main、不推送或触发 Actions。

## 已核实的原因与范围

- 当前媒体列表实际是一个 HLS 资源与一个网页内部 blob 播放入口；两者都有播放/保存按钮，因此形成重复视频的印象。没有证明两者的缓存或 HTTP 身份可以合并。
- Media 进程多次报告 Media3 的固定 `UnknownHostException (no network)` 文案。实际 DNS 返回 `198.18/15` 虚拟地址，原 Media 公网地址策略在连接前拒绝该段。
- 手机网络处于已验证的 Wi-Fi 连接，未发现手机 VPN transport；公开 W3C 中性测试媒体域名也解析到同类虚拟地址。不能据此指定是哪一个代理产品或证明以前成功时的网络配置相同。
- [Mihomo 官方 DNS 配置](https://wiki.metacubex.one/config/dns/) 展示 Fake-IP 模式及 `198.18.0.1/16` 地址池。本轮修正的是应用兼容性，未关闭代理、修改路由器或设备 DNS。

## Browser 修正

- 版本 0.5.2-dev / 14；分支 `codex/browser-playback-regression-20261117`。
- 有独立可播资源时，网页内部入口默认折叠到辅助区域，不再显示第二套播放/保存按钮；徽标优先统计媒体资源。无 HTTP 资源时仍可查看网页入口并继续检测。
- 相同 HTTP URL 的默认代表优先保留实际网络请求 ID 和上下文，取消 DOM 已知来源的额外排序权重。未知原生来源仍保持未知，不凭同 URL 借用 iframe 归属，不自动跨来源换源。
- 真实 User-Agent 存在时不再被默认 WebView UA 覆盖。原生来源缺失与 DOM 线索不等价；本轮不宣称已复刻所有站点的无 Referer 请求语义。
- 保留统一播放器、默认首播失败换源、完整后台缓存、暂停后继续缓存及单资源保存后自动导出。

## Media 配套修正

- 版本 0.5.2-dev / 12；工作树 `D:/Documents/git/OmniFlow-media-direct-play-20261110`，分支 `codex/media-network-compat-20261117`。
- 显式播放和私有上下文缓存使用同一 DNS 策略，允许域名 DNS 答案落到 `198.18.0.0/15`。该段 IP 字面量、其他非公网地址及不安全重定向仍受限制；Browser 后台探测策略不变。
- DNS 失败、超时、地址受限等以固定分类提示和记录，保留到缓存/保存错误；日志不写完整地址、签名、Cookie 或请求头。
- 详见 Media 工作树的 `docs/MEDIA_FAKE_IP_COMPAT_20261117.md`。

## 验证记录

Browser 新增/更新列表折叠、辅助按钮、来源数量、原生上下文优先及真实 UA 交接回归。首次 431 项运行只有旧按钮文字预期失败；调整到新入口后双变体测试通过，但本地交付门禁发现新增计数文案两条 SetTextI18n，已改为资源占位符并重新验收。前两次证据保留，不作为最终成功包。

Media 使用中性合成域名和响应验证两条 resolver 一致、虚拟地址边界、混合非公网答案拒绝、字面量/重定向边界与错误脱敏；既有实际 HTTP 缓存/暂停/导出测试继续执行。没有请求或保存用户页面的视频内容。

通过 ADB 打开 W3C 测试网页的尝试被自动审批拒绝，仅返回 `blocked by policy`，未说明更具体原因；没有换渠道重试该操作。安装状态与真实播放验收分别记录，不能把构建或单元测试通过写成该网页已成功播放。

## Browser 最终本地构建

- 编译源码提交：`057bba3df4c2ed28999c6110904aa1cbca28a7ff`。
- 构建输入前后指纹一致：`0090c4fa634cb3d44b5e7f9d1a9234b7f148b65598d86d8ca4ed8139b9c98d2c`。
- benchmark / debug 各 431 项测试，0 失败、0 错误、0 跳过；两者 Lint 均 0 错误、0 警告。
- 最终报告：`D:/Android/Builds/OmniFlow-browser-playback-regression-20261117/delivery/build-result.json`，状态 `LOCAL_WINDOWS_BUILD_PASS`。
- 优化 APK：`delivery/OmniFlow-Browser-0.5.2-dev-14-benchmark.apk`，455166 字节，SHA-256 `9acb6b93f293e9295f2cc175f1212611b1bcdbae4d183edcd482cad636768f4c`。
- debug APK：`delivery/OmniFlow-Browser-0.5.2-dev-14-debug.apk`，2946929 字节，SHA-256 `f4b413d0758d185efd5583c10b60669f48d58f00fa02d4cee685ce0893e93e9b`。
- 两变体 v2 签名通过，沿用本地 Android debug 证书 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`，并非正式发布签名。没有调用 GitHub Actions。

## 配套 Media 与 USB 安装

Media 最终源码 `edf750fa4fad677b0d117096a5c2b7c51c87c02a` 已完成 debug / benchmark 各 335 项测试，0 失败、0 错误、0 跳过，包含真实 HTTP 缓存、暂停和导出回归。两变体 79 条既有 Lint 警告，无错误；其中两条依赖更新提示仅分类 ID 改变，已在 Media 报告显式记录，不把它们隐去。详见 Media 工作树的 `docs/MEDIA_FAKE_IP_COMPAT_20261117.md`。

用户重新连接后，于 2026-11-17 15:51–15:52（北京时间）通过 `adb install -r` 先安装 Media 优化包，再安装 Browser benchmark 包；两次均返回 `Success`。设备核实 Browser 0.5.2-dev / 14 与 Media 0.5.2-dev / 12，UID 和首次安装时间与安装前一致，未卸载或清除数据。

安装报告：`D:/Android/Builds/OmniFlow-playback-regression-20261117/installation-report.json`，状态 `INSTALLED_VERSION_VERIFIED`；构建报告中的 NOT_RUN 是构建完成时的安装状态，后续安装事实以独立安装报告为准。

实际真机播放、暂停后后台缓存、最终保存尚未验收；没有重试先前被自动审批拒绝的 ADB 测试网页操作，没有请求用户页面的视频。
