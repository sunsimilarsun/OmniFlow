# GitHub Actions APK 存储与交付策略（2026-10-26 更新）

根据用户要求，每次成功编译都应自动上传可下载的 APK。此前“仅手动上传”的策略已被下述策略替换。

## 已确认的旧策略问题

以前每次正常 push/PR 构建会上传 Debug APK 和 Profile APK，未配置 `retention-days`，实际查询到的旧工件按约 90 天保留。每次 main push 还会自动创建含 APK 的 Preview Release，导致大量重复产物。

实测样本：main 成功的 #183/#184/#185 每次都有约 71.5 MB Debug 工件 + 36 MB Profile 工件，三次累计超过 320 MB（Actions 存储中的压缩工件）。历史有 25 个 Preview Releases，但**Release 附件不是 Actions Artifact，不能把清理 Release 计算成 Actions 产物配额的节省**。

## 新工作流策略

- PR / main 自动构建：执行 Kotlin/Flutter 单测、静态检查和 Debug APK 构建，**成功编译后自动上传 Debug APK Artifact**，保留 **3 天**。
- Profile APK：仅手动 `workflow_dispatch` 且 `build_profile=true` 时构建。
- 手动 `workflow_dispatch`：Debug 及所选 Profile APK 均在成功编译后自动上传，保留 **3 天**；不再提供关闭 APK 上传的开关。
- 工件包含 APK 及 SHA-256 校验文件，名称包含工作流运行编号与重跑次数；运行摘要提供工件下载链接和提交 SHA。
- 上传失败会让工作流失败，摘要明确标记交付未完成；本地文件生成成功不能替代已上传工件的下载验证。
- 创建 Preview Release：只有手动勾选 `publish_preview=true` 才执行；Release 资源不受该工件保留天数控制。
- 所有设定只影响**未来的新工件**，不会追溯改变旧工件的 `expires_at`。旧工件需显式删除。

## 立刻回收已有 Actions 存储

推荐脚本 `tools/cleanup_actions_artifacts.py`：
- 默认**只预览**，`--apply` 才调用 GitHub API 删除；
- 仅清理名为 `OmniFlow-…` 且包含 `debug/profile` 和 `apk` 的工作流工件；不删源码、Git Releases、测试报告或未知文件；
- 每个 Debug/Profile 类别保留最新 **2 个**；额外保护最近一次成功的 main 工作流运行及 `--keep-run` 指定的版本；
- 先打印预计删除数量、大小及前 20 个候选，确认后再执行；支持 `--max-delete` 分批控制。

本地推荐：安装 GitHub CLI 并登录具有本仓库 **Actions:write** 权限的用户。PowerShell：

```powershell
$env:GH_TOKEN = gh auth token
python tools/cleanup_actions_artifacts.py --repo sunsimilarsun/OmniFlow
# 审核预览，再执行：
python tools/cleanup_actions_artifacts.py --repo sunsimilarsun/OmniFlow --apply
Remove-Item Env:GH_TOKEN
```

Linux/macOS：

```bash
export GH_TOKEN="$(gh auth token)"
python3 tools/cleanup_actions_artifacts.py --repo sunsimilarsun/OmniFlow
# 查看输出后才执行
python3 tools/cleanup_actions_artifacts.py --repo sunsimilarsun/OmniFlow --apply
unset GH_TOKEN
```

可以用 `--keep-run 39721235963` 显式保留 #185；脚本已经默认自动保护最新成功的 main run，不必重复指定。

若 Runner 可用，可通过 Actions → **Cleanup superseded APK artifacts** → Run workflow，在 `execute=false` 下预览，再显式使用 `execute=true` 删除。**如果当前工作流在 0 steps 阶段失败，此入口也可能运行不了，此时必须使用本地脚本或 GitHub 网页的 Artifact 删除按钮。**

## 人工小批量清理（不要求任何 Runner）

打开已经被更新构建替代的 [main #183](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721042872) 和 [main #184](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721105412)，在 **Artifacts** 区域逐个删除 Debug/Profile 两项；保留最近一次成功的 [main #185](https://github.com/sunsimilarsun/OmniFlow/actions/runs/39721235963) 及当前真实测试所需的分支包。这四个低价值工件共约 **215 MB**，不包含旧 Release APK。

GitHub 文档说明工件删除无法撤销，需仓库写权限。删除工件后当前存储会下降，但已产生的本月计费使用量不会追溯消失，计费展示可能延迟 6–12 小时。

## 验收

1. 本脚本 3 项安全策略测试通过；在本地运行 dry-run、核实候选清单后再决定 `--apply`。
2. 用 `GET /repos/sunsimilarsun/OmniFlow/actions/artifacts` 复核剩余工件数量和总字节。
3. 验证 PR/main 后续成功构建自动上传 Debug APK，摘要链接可下载 APK 与校验文件；仍仅按手动选项创建 Preview Release。
4. 手动工作流成功构建的 Debug/Profile APK 自动上传，`expires_at` 约为创建后 3 天；重跑时使用不同工件名称。
5. 若仍出现 Runner 0 steps 失败，另查 Actions 账户额度/计费/Runner 服务；不能因为清理提交已合并就宣称运行故障必然已消失。

参考：[GitHub 移除 Workflow Artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/remove-workflow-artifacts) · [GitHub Actions 计费与存储](https://docs.github.com/en/billing/concepts/product-billing/github-actions)
