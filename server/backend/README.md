# server/backend

Rust 服务端：axum + sqlx/SQLite。对外提供 HTTP 接口与 WebSocket 推送，网页（`../web`）和手机端（`../../client`）都连它。

## 分层

调用方向永远是单向的：`api → application → domain`，持久化细节落在 `infrastructure` / `authentication::repository`。

```
src/
├── api/                  # 接入层：路由、参数解析、错误映射、响应格式
│   ├── app.rs            #   组装 Router、CORS、会话层，启动服务
│   ├── response.rs       #   AppResponse / ApiResponse 统一响应
│   ├── auth/             #   登录、登出、当前用户：mod.rs(路由) + handler.rs + model.rs
│   ├── setup/            #   初始化引导：mod.rs(路由) + handler.rs + model.rs
│   ├── users.rs          #   用户管理（管理员）
│   └── flow/             #   流转：设备上报、接管、WebSocket
├── application/          # 用例层：一个业务动作一个 service，编排仓储 + 领域规则
│   ├── auth/             #   登录：校验凭据 + 取权限（会话 cookie 仍由 api 层建）
│   └── setup/            #   初始化引导：model(入参/出参) + error + service
├── domain/               # 领域层：纯规则与模型，不依赖 axum、不碰 SQL
│   ├── account.rs        #   用户名/密码规则、分组与权限命名
│   └── setup.rs          #   初始化标记、初始化状态模型
├── authentication/       # 鉴权模块（axum-login）：backend、model、service、repository
│   └── repository/       #   users / groups / permissions 的 SQL
├── infrastructure/       # 基础设施：连接池与迁移、通用表（如 app_settings）
│   └── repository/
├── common/               # 无业务含义的小工具（时间等）
└── config/               # 配置加载（config/default.toml）
```

## 加新功能的落点

| 要做的事 | 放哪 |
| --- | --- |
| 新接口、新路由、请求/响应 DTO | `api/<模块>/`（大模块用目录：`mod.rs` 路由 + `handler.rs` + `model.rs`） |
| 一个业务动作（事务、多表写入、调外部服务） | `application/<模块>/service.rs` |
| 校验规则、状态判定、命名约定 | `domain/`（同一规则被两个入口用时就该下沉到这里） |
| 一条 SQL | `authentication/repository/`（鉴权相关）或 `infrastructure/repository/`（通用表） |
| 时间戳、字符串处理这类小工具 | `common/` |

规则示例：初始化引导和用户管理用的是同一套用户名/密码规则，所以它们在 `domain/account.rs` 里，`api/setup/handler.rs` 和 `api/users.rs` 都调这一份。

## 起服务

```bash
cargo run          # 0.0.0.0:3322，配置在 config/default.toml
```

首次启动自动建库并跑迁移，库里没有任何账号；浏览器打开网页后台会跳 `/setup` 设置管理员密码。
数据在 `data/biliflow.db`（已 gitignore，删掉即可重建）。

改了历史迁移文件后旧库会因校验和不符起不来，删掉 `data/biliflow.db`（含 `-wal`/`-shm`）重启即可。