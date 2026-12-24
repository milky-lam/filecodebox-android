# 快递柜 (FileCodeBox Android)

一个极简的 [FileCodeBox](https://github.com/vastsa/FileCodeBox) 安卓客户端，专门解决手机系统「分享」面板无法直接调用网页版的问题。

## 功能特性
- **系统分享直传**：在微信、相册、文件管理器点「分享」即可直接选择 **快递柜** 上传文件、安装包或文本。
- **突破 Cloudflare 100MB 限制**：超过 10 MB 的文件自动启用 **5 MB 分片流式上传**（支持断点续传），最高可传 500 MB。
- **一键取件**：输入取件码即可查看文本或直接调起系统下载。
- **自动云端编译**：通过 GitHub Actions 自动构建 `app-debug.apk` 并发布到 Releases。
