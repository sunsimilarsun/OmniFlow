# Browser 0.5.4 直接音频导航修复

用户在两款 0.5.3 安装后报告“下载缓存没问题”，但独立音频仍未嗅探到。提供的复现地址是含中文百分号编码路径的 `.m4a` 直链。仅对该地址请求 HEAD 元数据，返回 405；未读取音频正文、跟随重定向、下载或播放。现有 MediaProbeVerifier 在 HEAD 失败后仍以有界 GET 取样，因此不能把 HEAD 405 判为音频不可播放。

## 原因与修复

代码与合成 Activity 回归复现两个漏检顺序：主文档 GET 在 onPageStarted 之前记录后被清空；或 GET 在该回调之后到达，但携带上页 Referer，无法通过当前 frameSources 解析，而主请求不会被 iframe 队列接收。

新 BrowserMainMediaNavigation 只保留一条已观察的媒体主请求，15 秒、紧邻一次导航、精确 URL/context/epoch 约束。先重置导航状态再发布文档快照，发布后重读最新绑定，覆盖 IO 与页面回调交错。已知发起文档可作为该资源的独立来源能力，旧页面不会注册成当前 iframe；V3 的来源与目标 origin 规则不变。Cookie/Authorization 不进入暂存记录，点击播放时仍按目标 HTTPS URL 取得 Cookie。未知 Referer/Origin 不获来源授权。

中文/ASCII/百分号大小写等价只用于当前直接媒体文档匹配；真实已观察 URL 和签名查询原样交接。同 URL 非 GET 主请求原子撤销旧 GET 候选，阻止 DOM/download 回调及已在途核验复活；新实际 REQUEST 可重新登记。HTML 导航、过期记录、旧 renderer/世代仍清理。没有扩大到任意无后缀主文档、猜测未观察重定向或读取任意 fetch/XHR 响应体。

## 验证与交付

- 源提交 `9fe26fe53a2c870a692a94f0ae97ba0eb1a5e551`，分支 `codex/browser-direct-audio-20261117`；构建前后输入指纹 `79ba63bf989b459efbd6a7e4c8a4ac8cf4ffe38894d10a13d27e18874c327b56` 一致。
- 针对性 37 项测试通过；新增 6 项导航 helper 与 4 项真实 Activity 回调回归，覆盖两种回调顺序、中文路径、已知来源与目标 Cookie 的 V3 交接、未知来源过滤、非 GET 撤销、迟到核验、TTL/时钟回退、HTML 清理。测试使用合成地址，Robolectric 不代表真实 Chromium 网站验收。
- debug / benchmark 各 461 项测试，0 失败/错误/跳过；Lint 两变体均 0 错误、0 警告。
- 优化 APK：`D:\Android\Builds\OmniFlow-browser-direct-audio-20261117\verified\OmniFlow-Browser-0.5.4-dev-16-benchmark.apk`，462526 字节，SHA-256 `800d98a7812dade27a8d7d3dae9983b69156e43a42ae29e53f01f6c961fcc95f`。
- v2 签名通过，证书 `c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`；沿用本地测试签名。
- USB 安装于 `2026-11-17T10:04:13.4331167+00:00` 完成，adb install -r 返回 Success；手机版本 0.5.4-dev / 16，UID 和首次安装时间不变，未卸载/清除数据。Media 继续配套此前已安装的 0.5.3-dev / 13，本轮未改其代码或重新安装。

证据目录：`D:\Android\Builds\OmniFlow-browser-direct-audio-20261117`，构建报告 `verified/build-result.json`，安装状态以 `installation-report.json`（成功后生成）或 `installation-attempt.json` 为准，定向 XML 在 `targeted-junit`。

未运行 GitHub Actions、Flutter 或 connectedAndroidTest；未推送、PR、合并 main。0.5.3 的用户缓存确认与 0.5.4 的音频识别验证分别记录；新版本在该用户直链上的实际展示/播放仍待用户复测。
