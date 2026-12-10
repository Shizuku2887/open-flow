# OpenFlow 流转 API（open-flow-server / Rust）

手机端（`open-flow-app`）与后端 `open-flow-server` 之间的契约。
后端实现：`src/api/flow/`；Android 客户端：`app/src/main/java/com/shizuku/openflow/net/StateClient.kt`。

- **服务端**：`open-flow-server`（axum + sqlx/SQLite），默认 `0.0.0.0:3322`（见 `config/default.toml`）
- **路径前缀**：`/api/flow`（与既有 `/api/auth` 并列）
- **编码**：JSON / UTF-8，**snake_case**
- **回包信封**：沿用项目既有 `ApiResponse`

```json
{"code": 200, "message": "Success", "data": { }}
```

| code | HTTP | 含义 |
|---|---|---|
| 200 | 200 | 成功 |
| 40000 | 400 | 请求体/参数错误 |
| 40100 | 401 | 设备 token / 注册口令 / 登录态无效 |
| 40300 | 403 | 已登录但无权限（非管理员、非设备所有者、非公用设备） |
| 40400 | 404 | 设备/状态不存在 |
| 50000 | 500 | 服务端内部错误 |

### 权限模型

| 角色 | 判定 | 能看到的设备 | 能做什么 |
|---|---|---|---|
| 管理员 | `restricted.read` | **只看自己的 + 公用设备**（和普通用户一样） | 用户增删改查；管理自己名下设备与公用设备 |
| 普通用户 | `protected.read` | 自己的 + 公用设备 | 管理/删除自己的设备与公用设备 |
| 设备 | `X-Device-Token` | 自己 + 同账号的其他设备 + 公用设备 | 上报、拉命令、确认接管、自我删除；只能接管可见范围内的设备 |

> 管理员**没有**查看他人播放内容的权限：`GET /devices`、`GET /state`、`PATCH`、`DELETE` 都按归属过滤，
> 跨用户的请求一律 `403`；`takeover` 也只匹配「自己账号 + 公用设备」，猜别人的 `bvid` 不会生效。

失败时 `data = null`，`message` 为可读原因。Android 侧 `StateClient.envelopeData/envelopeMessage` 已按此解析。

---

## 1. 设备注册

`POST /api/flow/devices/register`

```json
{"device_id": "Pixel7-9f3c", "name": "Google Pixel 7", "model": "Pixel 7"}
```

| 头 | 说明 |
|---|---|
| `X-Register-Secret` | 当后端 `[flow] register_secret` 非空时必须携带 |

响应：

```json
{"code":200,"message":"Success","data":{
  "device_id": "Pixel7-9f3c",
  "token": "d1e8ee00…b2d1",
  "server_time": 1796793151.79
}}
```

- **幂等**：同一 `device_id` 重复注册返回同一 token（不会顶掉其他端）。
- token 由服务端用随机种子 SipHash 生成，256 位十六进制，落库 `flow_devices.token`（unique）。
- Android 首次上报前会自动注册一次并缓存到 `AppPrefs.deviceToken`；面板上也能手动「注册设备 / 重新注册」。

---

## 2. 鉴权

| 项 | 规则 |
|---|---|
| 头 | `X-Device-Token: <token>` |
| 缺失/无效 | `401` `{"code":40100,"message":"invalid device token"}` |
| 绑定 | 上传时请求体 `device_id` 必须与 token 所属设备一致，否则 401 |
| 免鉴权 | `GET /healthz`、`/api/auth/*`（后台自己的 session 体系） |

设备通道**不使用** axum-login 的 session cookie；session 只服务 `open-flow-ui` 后台。

---

## 3. 状态模型 `FlowStatePayload`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `device_id` | string(1..64) | ✅ | 设备标识，与 token 绑定 |
| `ts` | number | ✅ | 采集时刻，epoch 秒（小数带毫秒） |
| `seq` | i64 | ✅ | 单调递增，服务端丢弃旧包 |
| `app` | string | ⬜ | 被采集应用包名，B 站 `tv.danmaku.bili` |
| `active` | bool | ⬜ | 是否正在播（playing/buffering） |
| `play_state` | i32 | ⬜ | `PlaybackState`：0 无 / 1 停止 / 2 暂停 / 3 播放 / 6 缓冲 |
| `position_ms` | i64 | ⬜ | **`ts` 时刻的推算位置**（毫秒） |
| `updated_ms` | i64 | ⬜ | 原始锚点 elapsedRealtime，**仅调试**，读取方禁用 |
| `speed` | f64 | ⬜ | 倍速；非播放态按 0 处理 |
| `dur_sec` | i64 | ⬜ | 时长（秒），0 = 未知 |
| `title` | string? | ⬜ | 标题 |
| `media_id` | string? | ⬜ | B 站 MEDIA_ID，**= aid×10+(P−1)**，不是 aid 本身 |
| `bvid` | string? | ⬜ | `^BV[0-9A-Za-z]{9,12}$` |
| `cid` | string? | ⬜ | 当前分P cid |
| `p` | i32 | ⬜ | 当前分P（1 起） |
| `page_count` | i32 | ⬜ | 分P总数 |
| `part_name` | string? | ⬜ | 分P标题 |
| `confidence` | string? | ⬜ | `mediaId` / `manual` / `search` / `title-only` / `none` |
| `seekable` | bool | ⬜ | 源会话是否支持 `ACTION_SEEK_TO` |
| `live` | bool | ⬜ | 是否直播。直播时 `bvid`/`cid` 为空、`dur_sec=0`、`seekable=false` |
| `room_id` | i64? | ⬜ | 直播房间号（MediaSession 的 mediaId 若是 3–10 位纯数字，按 room_id 解析） |

服务端派生（只出现在读取类响应里）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `age_sec` | f64 | `server_time − ts` |
| `pos_sec` | f64 | 按 §5 算好的「此刻」进度 |
| `stale` | bool | `age_sec > 20`（**只看新鲜度**；`active=false` 只代表暂停/停止，仍可能新鲜） |
| `server_time` | f64 | 服务端 epoch 秒（用于校时） |

---

## 4. 接口

### 4.1 上报 `POST /api/flow/state`

请求：`FlowStatePayload`（snake_case，见 §3）。

响应：

```json
{"code":200,"message":"Success","data":{
  "server_time": 1796793157.42,
  "accepted": true,
  "seq": 1,
  "commands": ["pause"],
  "pending": [{"id":7,"bvid":"BV1JYC8z5EWq","from_device_id":"Pixel7-test",
               "created_at":1796796457064,"expires_at":1796796517064}]
}}
```

- `accepted=false`：`seq` 不大于已存值，本次被丢弃（仍 200，客户端无需重试）。
- `commands`：待执行命令，**取出即置 `consumed_at`**。目前只有 `pause`；未知命令客户端必须忽略。
- `pending`：本设备作为**被接管方**时，等待本人确认的公用设备接管请求。App 收到后弹确认框 + 高优先级通知。
- 这是命令的主通道；`GET /api/flow/commands` 是给不走上报的客户端准备的长轮询。

### 4.2 读单台 `GET /api/flow/state?device_id=<id>`

响应 `data` = 状态 + `age_sec/pos_sec/stale/server_time`。不存在 → `404` `40400`。

B 端点「接管」时要**现拉一次**，别用 2 秒轮询缓存里的旧值。

### 4.3 设备名单 `GET /api/flow/devices`

```json
{"code":200,"message":"Success","data":{"server_time":…,"devices":[ … ]}}
```

按 `ts` 倒序，最多 64 台（含"注册过但从未上报"的设备，`play_state=0`、`stale=true`）。
可见范围：后台登录 → 自己的设备 + 公用设备；设备 token → 自己 + 同账号其他设备 + 公用设备。
管理员没有额外可见性。
`devices[i]` 即 4.2 的对象结构，另外多几个归属字段：

| 字段 | 说明 |
|---|---|
| `bound` | 是否已绑定后台账号（匹配码认领过） |
| `user_id` | 绑定的账号 id，未绑定为 null |
| `shared` | 是否被管理员标记为**公用设备**（电视等），决定接管是否要确认 |
| `name` | 管理员/设备注册时填的显示名 |

### 4.4 接管声明 `POST /api/flow/takeover`

请求：

```json
{"bvid": "BV1JYC8z5EWq", "from_device_id": "Pixel7-test", "target_device_id": "V2338A-d299"}
```

直播用房间号（与 `bvid` 二选一）：

```json
{"room_id": 12345, "from_device_id": "LivingRoomTV", "target_device_id": "V2338A-d299"}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `bvid` | ⬜ | 已接管的视频；与 `room_id` 二选一 |
| `room_id` | ⬜ | 已接管的直播房间号 |
| `from_device_id` | ⬜ | 发起方设备。**该设备若是公用设备，接管需要对方确认** |
| `target_device_id` | ⬜ | 指定源端；省略则匹配所有在放该内容的设备 |

响应（直接生效）：

```json
{"code":200,"message":"Success","data":{
  "status":"done","matched":1,"queued":["pause"],
  "targets":["V2338A-d299"],"requests":[]
}}
```

响应（公用设备发起，转待确认）：

```json
{"code":200,"message":"Success","data":{
  "status":"pending","matched":0,"queued":[],"targets":[],
  "requests":[{"id":7,"bvid":"BV1JYC8z5EWq","from_device_id":"Pixel7-test",
               "created_at":1796796457064,"expires_at":1796796517064}]
}}
```

判定规则：

```
发起方 shared == true  且 目标设备 user_id 非空 且 目标 shared == false
    → 不排 pause，生成 flow_takeovers(status=pending)，60 秒内有效
    → 同一 (bvid, from, target) 未过期的 pending 会被复用，不会刷屏
其余情况（后台发起 / 个人设备发起 / 目标是公用设备）
    → 直接给目标排 pause，status=done
```

`matched=0` 且 `status=pending` 表示"在等确认"，不是失败。

### 4.5 标记公用设备 `PATCH /api/flow/devices/{device_id}`（后台登录）

```json
{"shared": true, "name": "客厅电视"}
```

```json
{"code":200,"message":"Success","data":{
  "device_id":"Pixel7-test","user_id":null,"shared":true,
  "name":"客厅电视","model":"Pixel 7",
  "created_at":1796793151790,"last_seen_at":1796793250159
}}
```

只传需要改的字段即可；设备不存在返回 `404`。
权限：管理员 / 设备所有者（`user_id`）/ 公用设备管理者，否则 `403`。

### 4.6 待确认/历史接管 `GET /api/flow/takeovers?status=pending`

- 设备 token → 只能看自己作为**被接管方**的请求（`device_id` 若传必须与 token 一致）
- 后台登录 → 看自己名下设备的请求

```json
{"code":200,"message":"Success","data":{"takeovers":[
  {"id":7,"bvid":"BV1JYC8z5EWq","from_device_id":"Pixel7-test",
   "target_device_id":"V2338A-d299","user_id":2,"status":"pending",
   "created_at":1796796457064,"expires_at":1796796517064}
],"server_time":1796796457078}}
```

查询时会把过期的 pending 折算成 `expired`。

### 4.7 允许 / 拒绝 `POST /api/flow/takeovers/{id}/approve|reject`

- 只有**播放方**能决策：设备 token 必须等于 `target_device_id`，或后台登录用户等于 `user_id`
- `approve` 会给该设备排一条 `pause`（"我让给你了"）
- 已处理 → `400 "该请求已处理"`；过期 → `400 "该请求已过期"`

```json
{"code":200,"message":"Success","data":{"id":7,"status":"approved",
  "bvid":"BV1JYC8z5EWq","target_device_id":"V2338A-d299"}}
```

### 4.13 删除设备 `DELETE /api/flow/devices/{device_id}`

允许：**设备自己**（`X-Device-Token` 对应 device_id）/ 管理员 / 设备所有者 / 公用设备管理者。

```json
{"code":200,"message":"Success","data":{"deleted":true,"device_id":"Pixel7-test"}}
```

会连带删除：`flow_states`、`flow_commands`、`flow_takeovers`（作为发起方或被接管方），
再删 `flow_devices`。设备侧之后需要重新注册；`403` 表示无管理权。

### 4.14 用户列表 `GET /api/users`（仅管理员）

```json
{"code":200,"message":"Success","data":{"users":[
  {"id":1,"username":"ferris","device_count":0,"permissions":["protected.read"],"is_admin":false},
  {"id":2,"username":"admin","device_count":1,
   "permissions":["protected.read","restricted.read"],"is_admin":true}
],"server_time":1796796923.79}}
```

非管理员调用返回 `403 {"code":40300,"message":"只有管理员可以管理用户"}`。
设备数按 `flow_devices.user_id` 统计。

### 4.15 新建用户 `POST /api/users`（仅管理员）

```json
{"username": "alice", "password": "至少6位", "groups": ["users"]}
```

```json
{"code":200,"message":"Success","data":{"user":{
  "id":3,"groups":["users"],"permissions":["protected.read"],"is_admin":false
}}}
```

校验：用户名 3–32 位（字母/数字/`_-.`）、密码 ≥6 位、分组必须存在、用户名唯一。
密码用 argon2id（argon2 0.6 自动加随机盐）。

### 4.16 修改用户 `PATCH /api/users/{id}`（仅管理员）

```json
{"username": "alice2", "password": "新密码", "groups": ["users", "superusers"]}
```

三个字段都可省略，只传要改的。
- 改分组时如果去掉 `superusers` 且它是**最后一个管理员** → `400 "至少要保留一个管理员"`
- 返回同 4.15 的 `user` 结构

### 4.17 删除用户 `DELETE /api/users/{id}`（仅管理员）

```json
{"code":200,"message":"Success","data":{"deleted":true,"id":3}}
```

- 不能删自己：`400 "不能删除当前登录的账号"`
- 不能删最后一个管理员：`400 "至少要保留一个管理员"`
- 删除时把该用户名下设备的 `flow_devices.user_id` 与 `flow_pairings.user_id` 置空，
  **设备本身保留**（可再被匹配码绑定）

### 4.18 分组列表 `GET /api/groups`（仅管理员）

```json
{"code":200,"message":"Success","data":{"groups":[
  {"name":"users","permissions":["protected.read"]},
  {"name":"superusers","permissions":["restricted.read"]}
]}}
```

给「新建用户 / 改分组」的勾选框用。

### 4.19 实时推送 `GET /api/flow/ws`（后台登录，WebSocket）

后台页面用一条 WebSocket 代替定时轮询：服务端只在数据变化时推一条「什么变了」，
页面收到后自己去重拉对应接口（权限过滤 / 数据裁剪仍然只有 REST 那一套）。

握手：普通 HTTP Upgrade，带后台 session cookie；未登录直接 `401`。

下行消息：

```json
{"type":"hello"}
{"type":"ping"}
{"type":"change","topic":"devices"}
```

- `hello`：刚连上，页面应整体重拉一次
- `ping`：每 20 秒一次，顺带让页面刷新「匹配码过期 / 接管过期」这类没有写操作的变化
- `change.topic`：`devices` / `pairings` / `takeovers` / `all`（客户端落后太多时给全量）

会触发推送的写操作：

| topic | 触发点 |
| --- | --- |
| `devices` | 设备注册、`POST /api/flow/state` 上报、`PATCH/DELETE` 设备、认领匹配码 |
| `pairings` | 生成匹配码、认领匹配码 |
| `takeovers` | 接管声明（产生待确认）、允许 / 拒绝、删除设备 |

客户端约定：断线按 1s→10s 退避重连，断开期间以 8 秒慢轮询兜底，连上后停止轮询。

### 4.8 命令长轮询 `GET /api/flow/commands?device_id=<id>&wait=<0..25>`

```json
{"code":200,"message":"Success","data":{"commands":["pause"]}}
```

取出即消费；超时返回空数组。与 4.1 共用同一队列（`flow_commands`）。

### 4.9 健康检查 `GET /healthz`

免鉴权、不套信封：

```json
{"ok":true,"devices":1,"uptime_sec":3600}
```

### 4.10 生成匹配码 `POST /api/flow/pairings`（后台登录）

```json
{"code":200,"message":"Success","data":{"code":"K2XC5S","expires_at":1796795795212,"expires_in":300}}
```

- 6 位、去掉了 `0/O/1/I/L` 等易混字符，5 分钟有效
- 同一账号可同时有多个未认领的码；认领后状态变 `claimed`

### 4.11 匹配记录 `GET /api/flow/pairings`（后台登录）

```json
{"code":200,"message":"Success","data":{"pairings":[
  {"code":"K2XC5S","status":"claimed","device_id":"V2338A-d299",
   "created_at":1796795495212,"expires_at":1796795795212,"claimed_at":1796795495335}
],"server_time":1796795495348}}
```

`status`：`pending` / `claimed` / `expired`（过期的 pending 由服务端即时折算）。最多返回最近 10 条。

### 4.12 认领匹配码 `POST /api/flow/pairings/claim`（设备 token）

```json
{"code": "K2XC5S"}
```

```json
{"code":200,"message":"Success","data":{"device_id":"V2338A-d299","user_id":2,"code":"K2XC5S"}}
```

- 校验：码存在、`status=pending`、未过期
- 成功：写 `flow_pairings.status=claimed/device_id/claimed_at`，并把 `flow_devices.user_id` 绑到该后台账号
- 失败：`400 bad_request`，`"匹配码无效或已过期"`
- 幂等：同一设备重复认领不同码会覆盖归属（换账号场景）

`GET /api/flow/devices` 里每台设备会多两个字段：`bound`（是否已绑定后台账号）、`user_id`。

---

## 5. 进度补偿公式

采集端上报的是「`ts` 时刻」的位置：

```
position_ms(ts) = anchor.position + (elapsedRealtime_now − anchor.updated) × (playing ? speed : 0)
```

读取方要不随时间漂移的「此刻」：

```
pos_sec(now) = position_ms / 1000 + (now − ts) × (play_state == 3 ? speed : 0)   // 下限 0
```

- `updated_ms` 是源设备的开机时长，**跨设备无共同基准**，禁止用于计算。
- 非播放态速度按 0，误差不随时间累积。
- 服务端已在 `pos_sec` 里算好，Android 的 `FlowState.positionSecAt()` 用同一公式。

---

## 6. 时序

```
手机A（在播）                    open-flow-server                  手机B（接管）
  │ POST /api/flow/state (5s)        │                                │
  ├─────────────────────────────────>│ upsert(seq) + 取命令            │
  │<──── data.commands: [] ──────────┤                                │
  │                                  │<── GET /api/flow/devices (2s) ──┤
  │                                  ├── devices[{bvid,pos_sec}] ─────>│
  │                                  │<── GET /api/flow/state ─────────┤ 点接管时现拉
  │                                  ├── {pos_sec: 919.4} ────────────>│
  │                                  │                                │ 打开 bvid + seekTo
  │                                  │<── POST /api/flow/takeover ─────┤ seek 成功
  │                                  │ insert flow_commands(pause)     │
  │<──── data.commands:["pause"] ────┤                                │
  │ TransportControls.pause()        │                                │
```

职责边界：**内容定位与 seek 在手机侧**，后端只做状态表 + 命令队列 + 审计。后端不需要 cookie，也不碰 B 站接口。

---

## 7. 存储

迁移：`migrations/20261209001_flow.sql`

| 表 | 关键列 | 说明 |
|---|---|---|
| `flow_devices` | `device_id`(unique)、`token`(unique)、`name`、`model`、`user_id`、`shared`、`created_at`、`last_seen_at` | 设备与 token；`user_id` 由匹配码认领写入；`shared` 由管理员在「设备管理」切换 |
| `flow_states` | `device_id`(pk)、`payload`(json)、`seq`、`ts`、`bvid`、`active`、`updated_at` | 只保留最新一条；`bvid` 建索引供 takeover 匹配 |
| `flow_commands` | `id`、`device_id`、`command`、`created_at`、`consumed_at` | `consumed_at is null` 即待取；重启不丢 |
| `flow_pairings` | `code`、`user_id`、`status`、`device_id`、`created_at`、`expires_at`、`claimed_at` | 匹配码；`code+status` 建索引 |
| `flow_takeovers` | `bvid`、`from_device_id`、`target_device_id`、`user_id`、`status`、`created_at`、`expires_at`、`resolved_at` | 公用设备接管的待确认请求；60s 过期 |

---

## 8. 配置

`config/default.toml`：

```toml
[flow]
# 留空 = 局域网内免口令注册；填了就要求 X-Register-Secret
register_secret = ""
```

`[server] port = "3322"` 即后端端口，Android 面板里填 `http://<host>:3322`。

---

## 9. 不在本版范围

- 推送（WebSocket/SSE）：当前 5s 上报 + 命令回带已满足；需要更低延迟再加 `/api/flow/events`
- 服务端代解析 `title → bvid`：故意留在手机侧（不想让后端承载风控/cookie）
- 多用户隔离、TLS、设备发现（mDNS）