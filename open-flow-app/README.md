# OpenFlow

把「手机上正在看的 B 站视频 + 进度」流转到另一台设备继续看。
纯 `MediaSession` 实现：**不注入、不 root、不装系统证书、不用无线 adb**。

本仓库是 Android 客户端（`open-flow-app`）；后端是同级的 **`open-flow-server`（Rust / axum / SQLite）**。

## 一、整体结构

```
        +---------- 设备 A：正在播 ----------+
        | NotificationListenerService       |
        |   -> MediaController              |
        |   -> PlaybackState(pos/speed)     |
        |   -> MediaMetadata(mediaId)       |
        |   -> 锚点推算实时进度              |
        +-----------------+-----------------+
                          | POST /api/flow/state  (5s, X-Device-Token)
                 +--------v-------------+
                 | open-flow-server     |  状态表 + 命令队列（SQLite）
                 | /api/flow/...        |  open-flow-ui 读同一份数据
                 +--------+-------------+
                          | 点「接管」时现拉一次
        +-----------------v-----------------+
        | 设备 B：同一个 APK                 |
        | deeplink 打开 bvid -> 等 session   |
        | TransportControls.seekTo -> play   |
        | -> POST /api/flow/takeover         |
        +-----------------------------------+
```

三条设计红线（沿用旧方案定稿）：

1. **进度用「锚点 + 速度」推算，不指望 B 站实时刷新**
   `pos = position + (elapsedRealtime_now - updated) * speed`；暂停时 `state=2`，速度按 0。
2. **落点用 `seekTo`，不赌 deeplink 的 `?t=`**
   B 站 session 的 `actions` 含 `ACTION_SEEK_TO`（实测 `0x34F`），deeplink 只负责定位内容。
3. **内容标识多层降级**
   `mediaId -> aid(=mediaId/10) -> metadata 扫描(BV/长数字) -> 标题+时长搜索 -> 候选人工点选 -> 只显示标题`。

## 二、代码地图

客户端：

| 路径 | 职责 |
|---|---|
| `bili/BiliAdapter.kt` | 抗改版隔离层：包名、mediaId、duration、track、actions 全收在这一个文件；含 `dumpMetadata` 与 `aidCandidates` |
| `bili/BiliApi.kt` | 内容翻译：`view?aid=` / `view?bvid=` / `search/type`，带缓存与 1.5s 限速、标题相似度校验 |
| `capture/PlaybackBridge.kt` | `MediaSessionManager.getActiveSessions()` 拿 `MediaController` |
| `capture/CaptureEngine.kt` | 采样循环：锚点推算 -> 内容解析 -> 发布状态 -> 定时上报 -> 执行 `pause` |
| `net/StateClient.kt` | 后端客户端：注册 / 上报 / 名单 / 接管（`HttpURLConnection`） |
| `restore/RestoreEngine.kt` | 接管：打开 -> 等 session -> `seekTo` -> `play` -> 通知后端（失败退浏览器） |
| `service/FlowNotificationListener.kt` | 通知使用权服务（唯一权限入口） |
| `service/FlowService.kt` | 前台服务 + 常驻通知（保活） |
| `ui/HomeScreen.kt` | 底部导航（4 个分页）与共享状态 |
| `ui/OnboardingScreen.kt` | 首次启动 5 步引导（后端 / 权限 / 匹配码 / B 站登录 / 完成） |
| `AppPrefs.kt` | 全部本地配置（后端、token、`onboarded`、采样与上报间隔、覆盖记忆、直播间记忆） |
| `ui/pages/*.kt` | 接续 / 本机 / 诊断 / 设置 四页 |
| `ui/Common.kt` | 卡片、状态行、时间格式化、复制、权限检测等公共件 |

后端：

| 路径 | 职责 |
|---|---|
| `open-flow-server/src/api/flow/mod.rs` | 路由 `/api/flow/*` + `/healthz` |
| `open-flow-server/src/api/flow/handler.rs` | 设备 token 鉴权、状态 upsert、命令队列、takeover |
| `open-flow-server/src/api/flow/model.rs` | `FlowStatePayload` 等 DTO（snake_case） |
| `open-flow-server/migrations/20261209001_flow.sql` | `flow_devices` / `flow_states` / `flow_commands` |

## 三、界面（6 步引导 + 4 个分页）

### 首次启动引导（`ui/OnboardingScreen.kt`）

装完第一次打开（或从「设置 → 初次引导 → 重新运行初次引导」）会进一个 6 步向导，
把散落在设置页里的配置一次配完，每步状态实时回读（去系统设置授权后回来会自动变绿）：

| 步 | 内容 | 是否必需 |
|---|---|---|
| 1 欢迎 | 它能做什么 / 接下来要配哪四件事 | — |
| 2 连接后端 | 后端地址 + 注册口令，**测试连接（`/healthz`）→ 注册设备**，显示设备 ID / token 状态 | ✅ 必需 |
| 3 绑定后台账号 | 6 位匹配码 → `POST /flow/pairings/claim`；实时回读本机 `user_id` 显示「已绑定 / 未绑定」，**未绑定时「下一步」禁用** | ✅ 必需 |
| 4 系统权限 | 通知使用权、通知权限（Android 13+）、电池优化白名单、使用情况访问，各带「去授权」 | 通知使用权必需，其余建议 |
| 5 B 站登录 | WebView 扫码登录，cookie 走 Keystore 加密；**只用来补全直播流转**（读观看历史拿 room_id） | 可选 |
| 6 完成 | 配置结果总览（含「账号绑定」）；「开始使用」= 写 `onboarded=true` + `autoStart=true` + 启动采集 | — |

**为什么「绑定账号」是必需**（服务端强制的可见范围，`handler.rs` 的 `/devices` 过滤）：

```sql
-- 设备 token 分支
where d.device_id = ? or d.shared = 1 or (? is not null and d.user_id = ?)
-- 后台 session 分支
where d.user_id = ? or d.shared = 1
```

没绑定时 `user_id` 是 `NULL`，两台设备既看不到对方、也不会出现在对方的列表里 → **跨设备接续直接不可用**。
实测（临时设备 `TEST-OB-1`，验完已删）：

```
unbound device sees: TEST-OB-1(bound=False)     ← 只看得见自己
PA2455 sees:         PA2455-3bdc(bound=True)    ← 也看不见 TEST-OB-1
```

所以引导里这一步会把「下一步」锁住（右上角「跳过」仍是出口，跳过时弹窗会明确说"仍然无法和其他设备流转"），
接续页在 `bound == false` 时也不再显示"暂无可接续的设备"，而是给出「还没绑定后台账号 + 去设置绑定」。
设置页的「设备匹配（必需）」卡片里同样常驻显示绑定状态。

B 站登录保持可选，但文案说明了它的真实用途：直播间的 MediaSession 只在切后台/小窗才出现，
登录后用「观看历史」补 `room_id`（`confidence=live-history`）；不登录就只能手填房间号，视频流转不受影响。

右上角「跳过」随时退出（也记为已引导，不会反复弹）；跳过时不启动采集，等你在设置里补齐。
引导不写 `onboarded` 之前 **不会** 自动拉起前台服务（`MainActivity` 里判断），
避免首次安装就出现常驻通知。引导内容在平板上居中限制 760dp 宽，横屏分栏下不会拉满整屏。

### 4 个分页

视觉与 `open-flow-ui` 对齐：浅蓝横向渐变底、**96% 白卡片（14dp 圆角 + 10% 蓝灰发丝边 + 自绘柔和阴影）**、
蓝 `#2563EB` 主色、Slate 文字色、11sp 状态胶囊、蓝青渐变进度条、底部玻璃导航。
主题固定浅色（不跟随系统深色/动态取色），与网页一致。

> 卡片阴影**不用 `Modifier.shadow`**：那个阴影会和半透明底色叠加，在卡片 padding 区透出一圈发灰的
> 「内框」（截图里像双层脏边框），而且对白卡片几乎不可见。现在是 `Common.kt` 里的 `softShadow`：
> `BlurMaskFilter` 自己画一层圆角模糊阴影，卡片本体（96% 白）压在上面，阴影只留在外侧；
> 编界靠 1dp 的 `CardEdge`（10% 蓝灰）发丝边。次级按钮也从「半透明白」改成「浅灰底 + 发丝边」，
> 因为卡片变白后原来那个几乎看不见。

| 分页 | 内容 |
|---|---|
| **接续**（首页） | 其他设备卡片：标题 / 进度 / P / BV / 新鲜度，按钮 **接管 · 浏览器续播 · 复制**；接管结果回显 |
| **本机** | 当前会话（进度、分P、BV/cid/mediaId、定位方式、是否可 seek）、搜索兜底候选（点一下记住）、复制续播链接 |
| **诊断** | selfCheck（`state/actions/seek/mediaId/aidCand/keys`）、metadata 快照、一键复制、近期日志 |
| **设置** | 后端地址 / 注册口令 / 设备注册与 token、**设备匹配（必需，含绑定状态）**、页面识别（使用情况访问）、B 站登录、采集开关、通知使用权、电池白名单、自动暂停、**重新运行初次引导**、删除本机设备 |

公用设备（电视等）由管理员在后台「设备管理」里打标。公用设备发起接管时，**不会直接抢播**：
后端生成待确认请求（60 秒有效），播放方的 App 收到高优先级通知 + 确认弹窗，允许后才排 `pause`。

Web 端（`open-flow-ui`）：**首页就是流转**（`/`），读 `/api/flow/devices` 并 2 秒自动刷新；
卡片上可以「继续播放」（网页 `?t=`）、「让源端暂停」（`POST /api/flow/takeover`）、复制链接，
并可把「发起方」切成某台公用设备，用来验证确认流程；「待我确认」区块可直接允许/拒绝。
旧链接 `/flow` 会重定向回首页。
「设备匹配」页生成 6 位匹配码，手机在 App 的「设置 → 设备匹配」输入后即绑定到该后台账号。
「设备管理」页可切换「公用设备」、**删除设备**（连带状态与命令）、看绑定账号与最后上报；
页面（以及所有设备接口）只给**自己的设备 + 公用设备**——**管理员也不例外**，看不到别人的播放内容。
「用户管理」页仅管理员（`restricted.read`）可见：新建用户、改分组、重置密码、删除账号，
并列出权限与已绑设备数；后端会阻止删自己 / 删掉最后一个管理员。
「设置」页显示当前账号与权限、应用版本/构建时间/API 地址、后端连通性，并提供退出登录。
Web 端用后台 session 鉴权，手机端用 `X-Device-Token`，两条路都通（后端 `authorize_read`）。

## 四、接口契约

**以 [docs/API.md](docs/API.md) 为准**（信封、鉴权、状态模型、命令、错误码、时钟与过期、补偿公式、时序、表结构）。

端点一览（前缀 `/api/flow`，回包 `{code,message,data}`）：

| 方法 | 路径 | 作用 |
|---|---|---|
| POST | `/api/flow/devices/register` | 设备注册，拿 `X-Device-Token`（可选 `X-Register-Secret`） |
| POST | `/api/flow/state` | 上报状态，`data.commands` 带命令（主通道） |
| GET | `/api/flow/state?device_id=` | 读单台（`age_sec`/`pos_sec`/`stale` 服务端算好） |
| GET | `/api/flow/devices` | 设备名单 |
| GET | `/api/flow/commands?device_id=&wait=0..25` | 长轮询拉命令 |
| POST | `/api/flow/takeover` | 接管声明，给源端排 `pause` |
| GET | `/healthz` | 健康检查（免鉴权、不套信封） |

## 五、怎么用

### 1. 起后端

```bash
cd ../open-flow-server
cargo run            # 默认 0.0.0.0:3322，SQLite 在 data/biliflow.db
```

首次启动自动跑迁移。要限制注册，在 `config/default.toml` 里设：

```toml
[flow]
register_secret = "换成你的口令"
```

### 2. 手机

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

首次启动会进**引导页**，按 6 步走完即可：

1. **连接后端**：填 `http://<host>:3322`（有口令就填），点「测试连接并注册」
2. **绑定后台账号**（必需）：先在网页「设备匹配」生成 6 位码，再在这里输入并绑定；
   不绑定的话服务端只让你看见自己，接续用不了
3. **系统权限**：通知使用权勾选 OpenFlow（唯一必需）；建议加电池白名单、授予使用情况访问
4. **B 站登录**（可选）：直播流转靠它读观看历史补房间号；视频流转不需要
5. **开始使用** → 自动启动采集
6. 播放任意 B 站视频，「本机」页立刻出现标题 / BV / 进度；出错看「诊断」

跳过了也不要紧：「设置」页里每一项都能单独改，点「初次引导 → 重新运行初次引导」能重跑一遍。

### 3. 另一台设备

装同一个 APK → 「接续」页点 **接管**：打开视频并 seek 到原进度（误差 1-2s），随后后端给源端排 `pause`。
没装 App 的终端用 **浏览器续播**（`?t=`，秒级）。

## 六、真机验证（各 1 分钟）

```bash
# 播放中 / 暂停后 / 拖动后各抓一次
adb shell "dumpsys media_session | grep -o 'state=PlaybackState {[^}]*}'"
```

- 暂停后 `state=2` -> 推算精确，纯 MediaSession 够用
- 拖动后 `position/updated` 刷新 -> 用户 seek 也能跟上；不刷新则误差=拖动距离
- 「诊断」页 `keys=` 确认 `MEDIA_ID` 还在；B 站改版只需改 `BiliAdapter`

## 七、mediaId 的真实定义（真机实测）

```
mediaId = aid * 10 + (分P序号 - 1)
```

实测样本：

```
mediaId = 1177510079378050
  view?aid=1177510079378050 -> code=-404     整串当 aid，错
  view?aid=117751007937805  -> code=0  BV1JYC8z5EWq  dur=325s     /10 才对
```

`BiliAdapter.aidCandidates()` 给 `[mediaId/10, mediaId]`（16 位以上先试 /10），
`CaptureEngine` 用 metadata 的 DURATION 做 ±3s 二次校验挑出正确那个，`pageHint()` 还原分P。

### 兜底链（mediaId 不出现或解不出时）

| 层 | 手段 | 说明 |
|---|---|---|
| 1 | `mediaId` -> `aid` | 最准，1 次请求 |
| 2 | 全量 metadata 扫描 | 在「诊断」页可复制，代码自动找 `BV...` 或 11-19 位数字 |
| 3 | 标题+时长搜索 | 书名号内文本、去噪声词、前缀、前 5 词；±3s 严格 / ±8s 放宽 |
| 4 | 候选人工点选 | 「本机」页点「用这个」，写入本地映射，之后自动命中 |
| 5 | 只显示标题 | 手动复制标题去 B 站搜 |

映射存 `SharedPreferences.overrides`（上限 200 条），键 `t:<标题>|<秒>`。

## 七之二、直播怎么定位（真机实测）

B 站直播的 MediaSession 长这样（真机 dump）：

```
MEDIA_ID          = "00"                     ← 不是房间号
TITLE             = 哔哩哔哩 · 正在直播中      ← 通用文案
ARTIST            = 小猪anna                  ← UP 名
DISPLAY_SUBTITLE  = 只有音乐最安全            ← 直播间标题
ALBUM_ART_URI     = .../bfs/live/user_cover/…  ← 封面路径带 /live/
DURATION=0  SEEKACTIONS 无 SEEK_TO
```

所以判定与反查分两步：

1. **判定直播**：封面 URI 含 `/bfs/live/`，或标题含「正在直播」（`BiliAdapter.isLiveMeta`）。
2. **反查房间**：`GET /x/frontend/finger/spi` 取 `buvid3` → 带 Cookie 搜
   `search/type?search_type=live_room&keyword=<UP名>`（不带 cookie 会 412）→
   按 `uname` + 直播间标题打分取 `roomid` → `room/v1/Room/get_info` 补全标题/状态。

反查失败时仍标记 `live=true`、`room_id=null`，卡片显示「房间未定位」，主按钮变成**「输入房间号」**——
手输房间号后打开直播间并声明接管（手机是对话框，网页是 prompt），不会退化成用「哔哩哔哩 · 正在直播中」去做标题搜索。

接管直播时不做 seek：按 `bilibili://live/<room>` → `bilibili://live.bilibili.com/<room>` → 浏览器
`live.bilibili.com/<room>` 的顺序尝试，每个 deeplink 最多等 15 秒进入直播态（标题「正在直播」或封面 `/bfs/live/`），
都失败就把链接复制到剪贴板并提示手动打开。Android 11+ 的包可见性坑：manifest 里补了 `https/http` 的 `<queries>`，
并且不再用 `resolveActivity` 当门禁（否则会误判"没有浏览器"）。

## 七之三、路由器抓包补房间号

B 站直播页在部分布局里（平板分栏、部分房间）根本不暴露标题/UP 文本，纯客户端拿不到房间号。
但直播流的 m3u8 是**明文 HTTP**，URL 里带 `cid=<房间号>`，可以在网关上抓：

```
http://<cdn>/live-bvc/.../index.m3u8?...&cid=32408436&...
```

OpenWrt 侧（`tools/` 内有脚本）：

```
apk add tcpdump
/usr/bin/openflow-live-hint.sh          # 每 10s 统计一次窗口内最多的 (源IP, cid)
/etc/init.d/openflow-hint enable        # procd 守护 + 开机自启
tail -f /tmp/openflow-hint.log          # 20:15:21 192.168.8.123 -> 32408436
```

后端新增：

```
POST /api/flow/live-hints   {"ip":"192.168.8.123","room_id":32408436,"source":"router"}
```

`flow_live_hints` 按 IP 存最近 3 分钟的提示；`GET /api/flow/devices` / `/state`
发现某设备 `live=true` 但 `room_id` 为空时，按它的 `lan_ip` 补上，`confidence=live-hint`。

手机端只多上报一个 `lan_ip`（`WifiManager` 取），不需要任何额外权限。

## 七之四、页面类型判定 + 观看历史同步直播间

**页面类型**（`PageStateProbe`）靠 `UsageStatsManager` 的 `ACTIVITY_RESUMED.className`：

```
LiveRoomActivityV3            → LIVE
UnitedBizDetailsActivity      → VIDEO
MainActivityV2                → BROWSE（不发布）
```

需要用户在「设置 → 特殊应用权限 → 使用情况访问」里给 OpenFlow 授权
（manifest 已声明 `PACKAGE_USAGE_STATS`，App 里有「去授权」入口）。没授权时退回旧逻辑。

**按类型分派**：

| 页面 | 优先级 |
|---|---|
| LIVE | 观看历史（`business=live`）→ 本地记忆 → 本页缓存；命中后 `confidence=live-history` |
| VIDEO | MediaSession → 标题+时长搜索 → 观看历史（`business=archive`，用 `progress` 兜底） |
| BROWSE | 不上报内容 |

**观看历史**（`BiliHistory`）需要 B 站登录：App 内 `passport.bilibili.com` 扫码，cookie 用
Keystore AES-GCM 加密存本机；只调 `/x/web-interface/history/cursor`。

实测：直播间页 `room=27841685《火车司机第一视角…》`；切到没看过的直播间会强制重查历史，
不会把上一个房间号带过去。

## 八、能力边界

| 能力 | 状态 |
|---|---|
| 迁移内容 + 进度 | 亚秒级推算，接管 1-2s 误差 |
| 播放 / 暂停状态 | 支持 |
| 分P定位 | `TRACK_NUMBER` 或时长匹配 |
| 精确落点 | `seekTo`；若被忽略则退化浏览器 `?t=` |
| 清晰度 / 倍速 / 弹幕设置 | B 站不暴露 |
| **直播** | 支持：`mediaId` 是 3–10 位纯数字时按 room_id 解析，拿到直播间标题/UP；**没有进度可迁移**，只打开直播间 |
| 番剧 / PGC | 无 bvid，只能标题（直播已单独支持） |
| 自动连播推荐队列 | session 不暴露 |
| 接收端未装 B 站 | 浏览器带 `t=` 打开 |

## 八之二、桌面小组件

`widget/FlowWidget.kt`，4×2 的 RemoteViews 组件，列出**其他设备**正在放的内容，点某一行直接接管：

```
OpenFlow                    1 台在播放
┌──────────────────────────────────────┐
│ 杏鲍菇                                │
│ LIVE · 房间 80397 · b498      接管    │
└──────────────────────────────────────┘
点一行接管 · 更新 13:41
```

| 位置 | 行为 |
|---|---|
| 某一行 | **直接进 B 站**（直播开同一个直播间，视频开同一个 BV/分P），同时给源端排 `pause` |
| 空白处 / 标题栏 | 打开应用 |
| 无设备 | 「暂无设备在播放」/「未配置后端，打开应用完成引导」 |

点击链路：`PendingIntent.getActivity` → `WidgetTakeoverActivity`（**透明、`noHistory` 的一次性弹射器**）
→ 后台线程读缓存 + `POST /flow/takeover` 通知源端 → 主线程 `startActivity(bilibili://…)` → 自己 `finish()`。
用户看到的只有「点卡片 → B 站起来了」，中间不出现 OpenFlow 界面。

为什么需要这个弹射器：Android 10+ 的后台启动限制（BAL）会把**广播接收器里**的
`startActivity(B 站)` 静默拦掉（日志正常，B 站就是不出现，实测过）。而由桌面通过 PendingIntent
拉起的 Activity 属于前台，它再启动 B 站是被允许的。透明主题让这一跳不可见。

数据：`GET /api/flow/devices` → 过滤掉本机、最多 3 台 → 按 `FlowState.toJson()` 存进
`SharedPreferences.widgetCache`；渲染时用 `positionSecAt()` 现算进度，所以刷新那一刻是准的。
刷新时机：系统 `APPWIDGET_UPDATE`（最短 30 分钟）+ **采集服务每 15 秒** + 应用在前台时每次轮询
（写缓存，渲染做 10 秒节流）。

两个 RemoteViews 的坑：

1. `<Space>` / `<View>` **不在 RemoteViews 白名单**里——用了之后整块卡片会一直转圈加载不出来；
2. 根布局要 `wrap_content`，否则设备只有一台时卡片中间会留一大片空白。

一个取舍：组件里点视频是「直接打开那个 BV/分P」，**不会**像应用内接管那样 seekTo 到源端进度
（那就得等 B 站起 session，做不到无界面）。要精确落点请进应用点「接管」。

## 九、构建

依赖已钉在 AGP 8.10 / compileSdk 35 可编译的组合：

```
core-ktx 1.13.1 · lifecycle 2.8.7 · activity-compose 1.9.3
compose-bom 2024.09.00（material3 1.3.0）· coroutines 1.9.0
```

```bash
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
cd ../open-flow-server && cargo build
```

### 图标与 logo

原图放在 `docs/logo/logo_white.png`（1024×1024，白底）。换图后重跑一次生成脚本即可：

```bash
python tools/gen_logo.py        # 依赖 Pillow
```

生成的东西：

| 输出 | 用途 |
|---|---|
| `res/drawable-nodpi/logo.png` | 内置 logo（512，白底已抠成透明，`BlurMaskFilter` 反预乘还原软边），引导页头部与欢迎页用 |
| `res/drawable-nodpi/ic_launcher_foreground.png` | 自适应图标前景：108dp 画布（432px），logo 占 62%，落在 72dp 安全区内 |
| `res/mipmap-*/ic_launcher.webp` | 传统图标（白底方块，logo 占 78%，48/72/96/144/192） |
| `res/mipmap-*/ic_launcher_round.webp` | 圆形图标（白圆底 + 圆形裁剪，logo 占 72%） |

`mipmap-anydpi/ic_launcher.xml` 与 `ic_launcher_round.xml` 都用同一套：
背景 `@color/ic_launcher_bg`（纯白）+ 前景 `@drawable/ic_launcher_foreground`，
同时声明 `<monochrome>`，Android 13+ 的主题图标会拿它的 alpha 做剪影。