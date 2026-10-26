# APK 编译与交付

- 用户要求编译并交付 APK 时，通过 `.github/workflows/android-apk.yml` 为对应提交构建并自动上传 GitHub Actions 工件。
- 确认上传步骤成功、工件存在，并在回复中提供 Actions 工件或运行的下载链接；同时说明提交 SHA 和 3 天保留期。
- 本地编译可用于验证。若 Actions 上传受 Runner、额度或权限阻塞，应如实报告阻塞；本地文件路径不能作为已验证的下载交付。
