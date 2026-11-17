# Browser / Media 0.5.3 保存、页面目录与音频修复

用户在 0.5.2 上确认能够播放，但保存提示没有可用于续读的内容校验标识；还报告播放列表缺少本页资源，网页独立歌曲未被嗅探。USB 脱敏日志出现多次 `cache_stream_fallback dns=NONE`，用户提示对应 `VALIDATOR_ABSENT`。该证据不证明暂停后的完整缓存成功。诊断见 `D:/Android/Builds/OmniFlow-device-validation-20261117/diagnosis.json`。

## 实现

- 不可核验的旧缓存不再永久阻止保存：自动建立新的独立缓存代次，完整响应从头缓存，保存请求等待新缓存完成。旧播放器捕获原代次并持有租约；旧读取失败不能停止新任务。新旧响应不拼接。进程重启、网络等待、失败状态和持久保存队列分别恢复。
- 播放与后台缓存独立；暂停前台播放不取消完整缓存。新无校验标识资源使用完整顺序响应；缓存重建可能重新消耗整份资源的流量。中断或资源实际变化不伪报保存成功。
- Browser 通过 V3 传递打开播放器时的本页资源快照，Media 展示“本页资源”，用户可显式切换。自动换源只在有播放器关联证据的同组内进行；每组保持自身请求上下文。V2 接收端自动降级并提示。
- 独立音频补齐 audio/source、音频 MIME/Accept 与 FLAC/Opus 等识别，保留原生请求上下文；Media 使用音频类型展示，HLS/DASH 仍按其清单类型处理。自动保存补齐 FLAC/Opus 文件格式。下载轨道准备使用独立的格式能力映射，不再依赖设备解码器；DRM、每段音视频完整选择和转封装格式检查仍保留。

目录上限为 40 组、每组 5 个候选、192 KiB；容量或上下文限制会提示未收录数量。目录是快照，网页后来发现的新资源需重新打开播放器。blob、附属音轨和子清单不作为独立根资源；没有 DOM/响应类型等证据的不透明地址仍可能漏检。相同 DOM 播放器被网站复用时仍存在历史地址语义限制。协议详见 `docs/contracts/media-page-playback-v3.md`。

## 本地验收

- Browser 源提交 `b0ef400b8f07b98097466dfcd928ca94de28e5b8`，构建前后指纹 `41c9db349647d8bf6b2d9dff707c02bb26822d931376965da6ada9693f6f9256` 一致。
- Media 源提交 `65e330aa9b4f78977d4bda8c02be7290f82e35c3`，157 项构建输入前后指纹 `88f604bb262620435b280784ec1996deb4e1fb7d410fd64446cb3a553accf221` 一致；54 份 canonical 生成源逐字节相同。
- Browser debug / benchmark 各 451 项测试，0 失败/错误/跳过；Lint 0 错误、0 警告。
- Media debug / benchmark 各 359 项测试，0 失败/错误/跳过；12 项既有指定 HTTP 用例和新增缓存恢复用例均通过。各变体前置 9 项夹具服务测试通过。
- Media Lint 0 错误、78 条既有警告；没有新增警告。逐条基线比较仅允许消息/文件相同且旧项等量消失的依赖提示 ID 重分类，明细保留在报告中。
- 测试使用中性合成 HTTP 媒体，覆盖真实播放器暂停后后台缓存完成、无校验标识缓存恢复、旧新内容隔离、MP4 音视频导出和保存请求等待；没有抓取或导出用户页面媒体。

首次 Browser 验收 449 项中 4 项失败，暴露额外资源 origin 缺少末尾 `/`，修正并补充归组回归后最终 451 项通过。首次 Media 验收 356 项中 2 项失败：一项为测试未配置 cacheDir 导出暂存空间，另一项暴露默认保存轨道选择依赖设备解码器导致音频未选中。前者补测试环境而不降低生产空间保护，后者修正生产下载能力工厂，并让真实 HLS/DASH 选择测试使用该工厂。第二次 359 项中 1 项失败，缓存已完整生成，但新增测试没有推进 Robolectric PAUSED 时钟，触发 Transformer 无输出样本看门狗；按既有真实导出测试的时钟推进方式修正，保留原有超时边界及音视频/字节断言。失败日志与 XML 分别保留在 attempt-1-failed / attempt-2-failed；最终验收使用修正后的完整源码。

第三次 Debug 编译和 359 项测试通过，但严格警告比较发现两条新增 StaticFieldLeak（一条旧 ApplySharedPref 提示消失，合计 80）。因此主动停止该次 Benchmark，保存 attempt-3-lint-stopped，不交付该候选。将缓存清理回调的应用 Context 改为弱引用后重新进行最终两变体验证。另有一次定向测试命令因 PowerShell 未引用 URL 参数失败，未执行测试，命令日志单独保留。

## APK 与 USB

两款均为本地测试签名的优化 APK，v2 签名已核验；不是正式发布签名。

- Browser `0.5.3-dev` / 15：`D:\Android\Builds\OmniFlow-browser-save-audio-page-20261117\verified\OmniFlow-Browser-0.5.3-dev-15-benchmark.apk`，459330 字节，SHA-256 `2ec7ad3ea5cf7da3baac74ebd52a72345e008c0327b61df3e391e32fd626a388`。
- Media `0.5.3-dev` / 13：`D:\Android\Builds\OmniFlow-media-save-audio-page-20261117\OmniFlow-Media-0.5.3-dev-13-optimized.apk`，2263616 字节，SHA-256 `221c34455e7357782eed17f1ba085f504632752ffe67e0a82737d8a0914ea56d`。

证书 SHA-256：`c56f6e68179eac4a7f98882e2b609e16d493f2e2f754bd5e466b60f6f977d713`。

USB 安装于 `2026-11-17T09:27:30.6215075+00:00` 完成，Media 后 Browser，均为 `adb install -r` 返回 Success。安装前后 UID、首次安装时间一致，未卸载或清除数据；版本核验为 Media 0.5.3-dev / 13、Browser 0.5.3-dev / 15。证据：`D:\Android\Builds\OmniFlow-device-validation-20261117\installation-report.json`。构建报告中的 NOT_RUN / installedThisTurn=false 表示构建阶段，后续安装以该独立报告为准。

本轮新版真机播放、暂停后完成缓存、保存文件及独立音频页面仍待用户操作验收；本地测试和安装成功不等同于该网页实测通过。未运行 connectedAndroidTest、Flutter 测试、GitHub Actions；未推送、创建 PR 或修改 main。
