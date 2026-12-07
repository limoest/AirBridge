# 免登录上传中转服务 (Cloudflare Worker)

如果希望普通用户在没有 GitHub 账号的情况下也能在 AirBridge App 中一键上传机型适配探测包（`airbridge-request-*.tar.gz`），可以免费部署这个 Worker：

1. 登录 [Cloudflare Dashboard](https://dash.cloudflare.com/) → **Workers & Pages** → 创建一个新 Worker，将 [upload-worker.js](upload-worker.js) 粘贴进去部署。
2. 在 Worker 的 **Settings → Variables and Secrets** 中添加：
   * `GITHUB_TOKEN`：你的 GitHub Fine-grained Token（需对 `limoest/AirBridge` 拥有 `Issues: Read and write` 与 `Contents: Read and write` 权限）
   * `GITHUB_REPO`：`limoest/AirBridge`
3. 把获得的 Worker URL（如 `https://airbridge-upload.xxx.workers.dev`）填入 App 贡献弹窗或 [DriverManager.java](../android/app/src/main/java/dev/limoest/airbridge/DriverManager.java) 的 `DEFAULT_UPLOAD_ENDPOINT` 中即可。
