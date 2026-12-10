# OpenFlow

手机看 B 站，后台接续：手机上采集播放进度，网页/平板上「继续播放」，或者反过来把手机上的播放停掉。
一个账号下多台设备，各自独立上报、互不串台。

## 仓库结构（CS 架构）

```
open-flow/
├── server/                 # 服务端：对外提供 HTTP + WebSocket
│   ├── backend/            #   Rust（axum + sqlx/SQLite）：API、鉴权、WebSocket 推送、迁移
│   └── web/                #   Vue 3 + Vite：后台界面（dev 端口 2233）
├── client/                 # 客户端：Android App（Kotlin + Compose）
└── README.md
```

服务端两部分是一体的：`web/` 只是 `backend/` 的前端，靠 `VITE_API_BASE_URL` 指向 `backend/` 的地址
（默认 `http://localhost:3322/api`）。

## 起服务端（后端 + 网页）

```bash
cd server/backend
cargo run                      # 默认 0.0.0.0:3322，配置在 config/default.toml

cd ../web
npm install
npm run dev                    # http://localhost:2233
```

首次启动会自动建库并跑迁移；没有出厂账号，浏览器打开后台会跳 `/setup` 设置管理员密码。
数据落在 `server/backend/data/biliflow.db`（SQLite，可随时删掉重建）。

## 起客户端

```bash
cd client
./gradlew :app:assembleDebug   # 产物在 client/app/build/outputs/apk/
```

手机端在「设置」里填后端地址（局域网 IP + 3322），注册设备 → 用后台生成的 6 位匹配码绑定账号。

## 文档

- 后端分层与落点：[server/backend/README.md](server/backend/README.md)
- 客户端 / 接口契约：[client/docs/API.md](client/docs/API.md)
- 客户端实现细节：[client/README.md](client/README.md)
- 后端网页：[server/web/README.md](server/web/README.md)