# streamhub-web

StreamHub 的展示前端（Vite + React + TypeScript）。页面：登录注册、首页推荐、关注、个人主页、视频播放、上传。

## 运行

需要 Node 22.12+，以及已经启动的依赖和三个 Java 服务（见仓库根目录 README）。

1. api 和 transcoder 访问对象存储需要凭证。启动它们的终端里先设置：

   ```bash
   export AWS_ACCESS_KEY_ID=streamhub AWS_SECRET_ACCESS_KEY=streamhub-secret
   ```

2. 对象存储里要有名为 `streamhub` 的桶，新的数据卷只需创建一次：

   ```bash
   curl --aws-sigv4 "aws:amz:us-east-1:s3" --user streamhub:streamhub-secret -X PUT http://localhost:9000/streamhub
   ```

3. transcoder 在宿主机上运行时，本机要装 `ffmpeg` 和 `ffprobe`。

4. 启动前端，打开 http://localhost:5173 ：

   ```bash
   npm ci
   npm run dev
   ```

用 Chrome 或 Firefox。refresh token 的 Cookie 带 `Secure`，Safari 预计不会在 `http://localhost` 上保存它（未实测），刷新页面后需要重新登录。

| 命令 | 作用 |
|---|---|
| `npm run dev` | 开发服务器，端口 5173 |
| `npm test` | 单元测试 |
| `npm run build` | 类型检查并打包到 `dist/` |
| `npm run preview` | 用打包结果运行，端口 4173，代理相同 |

后端地址不是默认值时，用环境变量 `STREAMHUB_API`（默认 `http://localhost:8080`）和 `STREAMHUB_STORAGE_ENDPOINT`（默认 `http://localhost:9000`，要和 api 的 `streamhub.storage.endpoint` 一致）。

## 几个设计

- **全部同源。** `/api` 代理到后端，因为 refresh token 是 SameSite=Strict Cookie。`/storage` 代理到对象存储，因为它没有返回 CORS 头，而分片上传要读 `ETag`。代理会还原 `Host`，预签名才有效。
- **登录状态。** access token 只在内存里。401 时用 Cookie 换新 token 再重试。refresh token 只能用一次，重复使用会吊销整个会话，所以同一标签页内合并刷新，多个标签页用 Web Locks 排队，并用 BroadcastChannel 把新 token 交给其他标签页。
- **上传。** 浏览器算 MD5（用于秒传），再把分片直接 PUT 到对象存储，同时 3 片，每片最多试 3 次，视频不经过 api。
