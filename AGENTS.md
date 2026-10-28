# OmniFlow 开发与 GitHub Actions 授权

## GitHub Actions 必须由用户逐次明确批准

- **默认禁止启动 GitHub Actions。** 未经用户本轮明确同意，不调用 workflow_dispatch、不 rerun job、不通过 push/PR/main merge 触发 workflow，也不间接要求其他人或工具触发。
- 推送代码前核对当前工作流的 `push` / `pull_request` 等触发器、目标分支和是否关联已有 PR。无批准时，只能写入确认不会触发 Actions 的独立分支；**不创建、更新或合并会触发 CI 的 PR**。
- 自动化构建需要用户明确授权后单独执行。授权仅适用于用户批准的具体提交、工作流和执行，不延伸到后续开发。
- 无授权时允许离线审查、修改、提交到不会触发 Actions 的分支、本地测试和本地 APK 编译。不得把没有执行的 Actions/Flutter/Android 测试说成通过。
- 新 GitHub Actions 工作流必须默认手动运行（`workflow_dispatch`），其调用仍需用户同意；不得重建自动 push/PR 触发器。

## APK 编译与交付

- 用户明确要求构建并且**明确批准对应 GitHub Actions** 时，才通过 `.github/workflows/android-apk.yml` 在对应 SHA 上构建、上传工件，并确认上传步骤、工件、下载链接及保留期。
- 本地构建仅作为本地证据；CI 受 Runner/账户额度/权限阻塞不能推断编译成功或失败。
- 不直接覆盖 `main` / 集成分支；保留功能、源码路径、测试及未验证项目的真实交接。
