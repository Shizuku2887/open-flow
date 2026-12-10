use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use axum::{
    Json,
    extract::{Path, Query, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode},
    response::{IntoResponse, Response},
};
use serde_json::json;

use crate::api::response::AppResponse;
use crate::authentication::backend::AuthSession;

use super::model::{
    ClaimRequest, ClaimResponse, CommandsResponse, DevicePatch, DeviceRow, FlowStatePayload,
    HealthResponse, LiveHintRequest, PairingCreateResponse, PairingRow, PendingTakeover, RegisterRequest,
    RegisterResponse, StateQuery, TakeoverQuery, TakeoverRequest, TakeoverResponse, TakeoverRow,
    UploadResponse,
};

#[derive(Clone)]
pub struct FlowCtx {
    pub db: sqlx::SqlitePool,
    pub register_secret: Option<String>,
}

static START: OnceLock<Instant> = OnceLock::new();

fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// 用进程级随机种子的 SipHash 拼一个 256 位 token，不引入额外依赖。
fn new_token() -> String {
    use std::collections::hash_map::RandomState;
    use std::hash::{BuildHasher, Hasher};

    let mut out = String::with_capacity(64);
    for round in 0..4u64 {
        let mut hasher = RandomState::new().build_hasher();
        hasher.write_u128(SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
        hasher.write_u64(round);
        out.push_str(&format!("{:016x}", hasher.finish()));
    }
    out
}

/// 6 位匹配码：去掉易混字符（0/O、1/I/L）。
fn pairing_code() -> String {
    const ALPHABET: &[u8] = b"23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    use std::collections::hash_map::RandomState;
    use std::hash::{BuildHasher, Hasher};

    let mut out = String::with_capacity(6);
    for round in 0..6u64 {
        let mut hasher = RandomState::new().build_hasher();
        hasher.write_u128(
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_nanos())
                .unwrap_or(0),
        );
        hasher.write_u64(round);
        let idx = (hasher.finish() as usize) % ALPHABET.len();
        out.push(ALPHABET[idx] as char);
    }
    out
}

fn internal(e: impl std::fmt::Display) -> Response {
    AppResponse::<()>::internal_error(e.to_string()).into_response()
}

fn forbidden() -> Response {
    AppResponse::<()>::unauthorized("invalid device token").into_response()
}

async fn authorize(ctx: &FlowCtx, headers: &HeaderMap) -> Result<String, Response> {
    let token = headers
        .get("x-device-token")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .trim()
        .to_string();
    if token.is_empty() {
        return Err(forbidden());
    }
    let row: Option<DeviceRow> =
        sqlx::query_as::<_, DeviceRow>("select device_id, token from flow_devices where token = ?")
            .bind(&token)
            .fetch_optional(&ctx.db)
            .await
            .map_err(internal)?;
    match row {
        Some(device) => {
            let _ = sqlx::query("update flow_devices set last_seen_at = ? where device_id = ?")
                .bind(now_millis())
                .bind(&device.device_id)
                .execute(&ctx.db)
                .await;
            Ok(device.device_id)
        }
        None => Err(forbidden()),
    }
}

/// 读接口/接管接口：设备 token 或后台登录（open-flow-ui 用）都能过。
async fn authorize_read(
    ctx: &FlowCtx,
    headers: &HeaderMap,
    session: &AuthSession,
) -> Result<(), Response> {
    let has_device_token = headers
        .get("x-device-token")
        .and_then(|v| v.to_str().ok())
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);

    if has_device_token {
        return authorize(ctx, headers).await.map(|_| ());
    }
    if session.user().await.is_some() {
        return Ok(());
    }
    Err(AppResponse::<()>::unauthorized("需要设备 token 或后台登录").into_response())
}

/// 当前登录用户的权限名集合
async fn user_permissions(ctx: &FlowCtx, user_id: i64) -> Vec<String> {
    sqlx::query_scalar::<_, String>(
        "select distinct p.name from users \
         join users_groups ug on ug.user_id = users.id \
         join groups_permissions gp on gp.group_id = ug.group_id \
         join permissions p on p.id = gp.permission_id \
         where users.id = ?",
    )
    .bind(user_id)
    .fetch_all(&ctx.db)
    .await
    .unwrap_or_default()
}

/// 管理员 = 拥有 restricted.read（superusers 组）
pub async fn is_admin(ctx: &FlowCtx, user_id: i64) -> bool {
    user_permissions(ctx, user_id)
        .await
        .iter()
        .any(|p| p == "restricted.read")
}

struct DeviceMeta {
    user_id: Option<i64>,
    shared: bool,
}

async fn load_device_meta(ctx: &FlowCtx, device_id: &str) -> Result<Option<DeviceMeta>, Response> {
    let row: Result<Option<(Option<i64>, i64)>, sqlx::Error> =
        sqlx::query_as("select user_id, shared from flow_devices where device_id = ?")
            .bind(device_id)
            .fetch_optional(&ctx.db)
            .await;
    match row {
        Ok(Some((user_id, shared))) => Ok(Some(DeviceMeta {
            user_id,
            shared: shared != 0,
        })),
        Ok(None) => Ok(None),
        Err(err) => Err(internal(err)),
    }
}

/// 后台登录用户能否操作这台设备：所有者 / 公用设备。
/// 管理员也没有特权——管理员管的是账号，不是别人的播放内容。
async fn can_manage(_ctx: &FlowCtx, user_id: i64, meta: &DeviceMeta) -> bool {
    meta.shared || meta.user_id == Some(user_id)
}

/// 设备归属账号（未绑定时为 None）
async fn device_owner(ctx: &FlowCtx, device_id: &str) -> Result<Option<i64>, Response> {
    let row: Result<Option<Option<i64>>, sqlx::Error> =
        sqlx::query_scalar("select user_id from flow_devices where device_id = ?")
            .bind(device_id)
            .fetch_optional(&ctx.db)
            .await;
    match row {
        Ok(value) => Ok(value.flatten()),
        Err(err) => Err(internal(err)),
    }
}

fn has_device_token(headers: &HeaderMap) -> bool {
    headers
        .get("x-device-token")
        .and_then(|v| v.to_str().ok())
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false)
}

async fn take_commands(ctx: &FlowCtx, device_id: &str) -> Result<Vec<String>, Response> {
    let rows: Vec<(i64, String)> = sqlx::query_as(
        "select id, command from flow_commands \
         where device_id = ? and consumed_at is null order by id asc limit 64",
    )
    .bind(device_id)
    .fetch_all(&ctx.db)
    .await
    .map_err(internal)?;

    if rows.is_empty() {
        return Ok(Vec::new());
    }
    let stamp = now_millis();
    for (id, _) in &rows {
        sqlx::query("update flow_commands set consumed_at = ? where id = ?")
            .bind(stamp)
            .bind(id)
            .execute(&ctx.db)
            .await
            .map_err(internal)?;
    }
    Ok(rows.into_iter().map(|(_, command)| command).collect())
}

fn enrich(payload: &FlowStatePayload, now: f64) -> serde_json::Value {
    let mut value = serde_json::to_value(payload).unwrap_or_else(|_| json!({}));
    if let Some(obj) = value.as_object_mut() {
        let age = now - payload.ts;
        obj.insert("age_sec".into(), json!(age));
        obj.insert("pos_sec".into(), json!(payload.position_sec_at(now)));
        obj.insert("stale".into(), json!(age > 20.0));
    }
    value
}

/// 路由器抓包给的房间号（同 IP、3 分钟内有效）
async fn hint_room(ctx: &FlowCtx, ip: Option<&str>) -> Option<i64> {
    let ip = ip?.trim();
    if ip.is_empty() {
        return None;
    }
    let row: Option<(i64, i64)> = sqlx::query_as::<_, (i64, i64)>(
        "select room_id, ts from flow_live_hints where ip = ?",
    )
    .bind(ip)
    .fetch_optional(&ctx.db)
    .await
    .ok()?;
    let (room, ts) = row?;
    if now_millis() - ts > 180_000 {
        return None;
    }
    Some(room)
}

/// enrich + 用路由器提示补 room_id
async fn enrich_with_hint(ctx: &FlowCtx, payload: &FlowStatePayload, now: f64) -> serde_json::Value {
    let mut value = enrich(payload, now);
    if payload.live && payload.room_id.is_none() {
        if let Some(room) = hint_room(ctx, payload.lan_ip.as_deref()).await {
            if let Some(obj) = value.as_object_mut() {
                obj.insert("room_id".into(), json!(room));
                obj.insert("confidence".into(), json!("live-hint"));
            }
        }
    }
    value
}

/// POST /api/flow/live-hints —— 路由器（或任何旁路抓包）把观测到的房间号告诉后端
pub async fn post_live_hint(
    State(ctx): State<FlowCtx>,
    payload: Result<Json<LiveHintRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };
    if req.room_id <= 0 {
        return AppResponse::<()>::bad_request("room_id 必填").into_response();
    }
    let ip = req.ip.unwrap_or_default().trim().to_string();
    if ip.is_empty() {
        return AppResponse::<()>::bad_request("ip 必填").into_response();
    }
    let stamp = now_millis();
    let query = "insert into flow_live_hints (ip, room_id, ts, source) values (?, ?, ?, ?) \
                 on conflict(ip) do update set room_id = excluded.room_id, ts = excluded.ts, source = excluded.source";
    if let Err(err) = sqlx::query(query)
        .bind(&ip)
        .bind(req.room_id)
        .bind(stamp)
        .bind(req.source.unwrap_or_else(|| "router".into()))
        .execute(&ctx.db)
        .await
    {
        return internal(err);
    }
    AppResponse::ok(json!({ "ip": ip, "room_id": req.room_id })).into_response()
}

/// POST /api/flow/devices/register
pub async fn register(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    payload: Result<Json<RegisterRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };

    let device_id = req.device_id.trim().to_string();
    if device_id.is_empty() || device_id.len() > 64 {
        return AppResponse::<()>::bad_request("device_id 必填且长度 ≤ 64").into_response();
    }

    if let Some(secret) = ctx.register_secret.as_deref().map(str::trim) {
        if !secret.is_empty() {
            let got = headers
                .get("x-register-secret")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("");
            if got != secret {
                return AppResponse::<()>::unauthorized("bad register secret").into_response();
            }
        }
    }

    let existing: Result<Option<String>, sqlx::Error> =
        sqlx::query_scalar("select token from flow_devices where device_id = ?")
            .bind(&device_id)
            .fetch_optional(&ctx.db)
            .await;
    let token = match existing {
        Ok(Some(token)) => token,
        Ok(None) => {
            let token = new_token();
            let stamp = now_millis();
            if let Err(err) = sqlx::query(
                "insert into flow_devices (device_id, name, model, token, created_at, last_seen_at) \
                 values (?, ?, ?, ?, ?, ?)",
            )
            .bind(&device_id)
            .bind(&req.name)
            .bind(&req.model)
            .bind(&token)
            .bind(stamp)
            .bind(stamp)
            .execute(&ctx.db)
            .await
            {
                return internal(err);
            }
            token
        }
        Err(err) => return internal(err),
    };

    AppResponse::ok(RegisterResponse {
        device_id,
        token,
        server_time: now_secs(),
    })
    .into_response()
}

/// POST /api/flow/state
pub async fn upload(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    payload: Result<Json<FlowStatePayload>, JsonRejection>,
) -> Response {
    let Json(state) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };

    let authed = match authorize(&ctx, &headers).await {
        Ok(device_id) => device_id,
        Err(resp) => return resp,
    };
    if authed != state.device_id {
        return AppResponse::<()>::unauthorized("device_id 与 token 不匹配").into_response();
    }

    // 以 ts（设备时钟，秒）为主判断新旧：重装/清数据后 seq 会从 1 重新开始，
    // 只比 seq 会导致"一直上报成功但状态永远不更新"。
    let prev: Result<Option<(i64, f64)>, sqlx::Error> =
        sqlx::query_as("select seq, ts from flow_states where device_id = ?")
            .bind(&state.device_id)
            .fetch_optional(&ctx.db)
            .await;
    let accepted = match prev {
        Ok(prev) => prev
            .map(|(prev_seq, prev_ts)| state.ts >= prev_ts || state.seq > prev_seq)
            .unwrap_or(true),
        Err(err) => return internal(err),
    };

    if accepted {
        let payload = match serde_json::to_string(&state) {
            Ok(text) => text,
            Err(err) => return internal(err),
        };
        let query = "insert into flow_states (device_id, payload, seq, ts, bvid, room_id, active, updated_at) \
                     values (?, ?, ?, ?, ?, ?, ?, ?) \
                     on conflict(device_id) do update set \
                        payload = excluded.payload, seq = excluded.seq, ts = excluded.ts, \
                        bvid = excluded.bvid, room_id = excluded.room_id, \
                        active = excluded.active, updated_at = excluded.updated_at";
        if let Err(err) = sqlx::query(query)
            .bind(&state.device_id)
            .bind(payload)
            .bind(state.seq)
            .bind(state.ts)
            .bind(state.bvid.clone())
            .bind(state.room_id)
            .bind(if state.active { 1 } else { 0 })
            .bind(now_millis())
            .execute(&ctx.db)
            .await
        {
            return internal(err);
        }
    }

    let commands = match take_commands(&ctx, &state.device_id).await {
        Ok(commands) => commands,
        Err(resp) => return resp,
    };

    let pending = match pending_for(&ctx, &state.device_id).await {
        Ok(pending) => pending,
        Err(resp) => return resp,
    };

    AppResponse::ok(UploadResponse {
        server_time: now_secs(),
        accepted,
        seq: state.seq,
        commands,
        pending,
    })
    .into_response()
}

/// GET /api/flow/state?device_id=
pub async fn get_state(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    Query(q): Query<StateQuery>,
) -> Response {
    if let Err(resp) = authorize_read(&ctx, &headers, &session).await {
        return resp;
    }
    let Some(device_id) = q.device_id.as_deref().map(str::trim).filter(|s| !s.is_empty()) else {
        return AppResponse::<()>::bad_request("device_id required").into_response();
    };

    // 后台登录用户只能看自己的设备或公用设备（管理员也一样）
    if !has_device_token(&headers) {
        let Some(user) = session.user().await else {
            return AppResponse::<()>::unauthorized("需要后台登录").into_response();
        };
        let me = *user.id();
        match load_device_meta(&ctx, device_id).await {
            Ok(Some(meta)) if meta.shared || meta.user_id == Some(me) => {}
            Ok(Some(_)) => {
                return AppResponse::<()>::forbidden("无权查看该设备").into_response()
            }
            Ok(None) => {}
            Err(resp) => return resp,
        }
    } else {
        // 设备同样只能看自己的、同账号的、公用设备
        let me_device = match authorize(&ctx, &headers).await {
            Ok(device_id) => device_id,
            Err(resp) => return resp,
        };
        if device_id != me_device {
            let owner = match device_owner(&ctx, &me_device).await {
                Ok(owner) => owner,
                Err(resp) => return resp,
            };
            match load_device_meta(&ctx, device_id).await {
                Ok(Some(meta)) if meta.shared || (owner.is_some() && meta.user_id == owner) => {}
                Ok(Some(_)) => {
                    return AppResponse::<()>::forbidden("无权查看该设备").into_response()
                }
                Ok(None) => {}
                Err(resp) => return resp,
            }
        }
    }

    let row: Result<Option<(String,)>, sqlx::Error> =
        sqlx::query_as("select payload from flow_states where device_id = ?")
            .bind(device_id)
            .fetch_optional(&ctx.db)
            .await;
    match row {
        Ok(Some((payload,))) => match serde_json::from_str::<FlowStatePayload>(&payload) {
            Ok(state) => {
                let mut value = enrich_with_hint(&ctx, &state, now_secs()).await;
                if let Some(obj) = value.as_object_mut() {
                    obj.insert("server_time".into(), json!(now_secs()));
                }
                AppResponse::ok(value).into_response()
            }
            Err(err) => internal(err),
        },
        Ok(None) => AppResponse::<()>::not_found("该设备尚未上报状态").into_response(),
        Err(err) => internal(err),
    }
}

/// GET /api/flow/devices
pub async fn list_devices(State(ctx): State<FlowCtx>, headers: HeaderMap, session: AuthSession) -> Response {
    if let Err(resp) = authorize_read(&ctx, &headers, &session).await {
        return resp;
    }

    let rows: Result<
        Vec<(String, Option<String>, Option<i64>, i64, Option<i64>, Option<String>)>,
        sqlx::Error,
    > = if has_device_token(&headers) {
        // 设备只能看到：自己、同账号的其他设备、公用设备（避免手机号设备越权围观别人）
        let me_device = match authorize(&ctx, &headers).await {
            Ok(device_id) => device_id,
            Err(resp) => return resp,
        };
        let owner = match device_owner(&ctx, &me_device).await {
            Ok(owner) => owner,
            Err(resp) => return resp,
        };
        sqlx::query_as(
            "select d.device_id, s.payload, d.user_id, d.shared, d.last_seen_at, d.name \
             from flow_devices d left join flow_states s on s.device_id = d.device_id \
             where d.device_id = ? or d.shared = 1 or (? is not null and d.user_id = ?) \
             order by coalesce(s.ts, 0) desc, d.created_at desc limit 64",
        )
        .bind(&me_device)
        .bind(owner)
        .bind(owner)
        .fetch_all(&ctx.db)
        .await
    } else {
        // 后台登录：自己的设备 + 公用设备（管理员同样不越权观看）
        let Some(user) = session.user().await else {
            return AppResponse::<()>::unauthorized("需要后台登录").into_response();
        };
        let me = *user.id();
        sqlx::query_as(
            "select d.device_id, s.payload, d.user_id, d.shared, d.last_seen_at, d.name \
             from flow_devices d left join flow_states s on s.device_id = d.device_id \
             where d.user_id = ? or d.shared = 1 \
             order by coalesce(s.ts, 0) desc, d.created_at desc limit 64",
        )
        .bind(me)
        .fetch_all(&ctx.db)
        .await
    };
    let rows = match rows {
        Ok(rows) => rows,
        Err(err) => return internal(err),
    };

    let now = now_secs();
    let mut devices: Vec<serde_json::Value> = Vec::with_capacity(rows.len());
    for (device_id, payload, user_id, shared, last_seen_at, name) in rows {
        // 有上报用真实状态；只注册过没上报过（或状态被清）也要能出现在列表里
        let mut value = match payload
            .as_deref()
            .and_then(|text| serde_json::from_str::<FlowStatePayload>(text).ok())
        {
            Some(state) => enrich_with_hint(&ctx, &state, now).await,
            None => {
                let ts = last_seen_at.map(|ms| ms as f64 / 1000.0).unwrap_or(0.0);
                json!({
                    "device_id": device_id,
                    "ts": ts,
                    "seq": 0,
                    "app": "",
                    "active": false,
                    "play_state": 0,
                    "position_ms": 0,
                    "updated_ms": 0,
                    "speed": 0.0,
                    "dur_sec": 0,
                    "title": null,
                    "media_id": null,
                    "bvid": null,
                    "cid": null,
                    "p": 1,
                    "page_count": 1,
                    "part_name": null,
                    "confidence": "none",
                    "seekable": false,
                    "age_sec": if ts > 0.0 { now - ts } else { 1.0e9 },
                    "pos_sec": 0.0,
                    "stale": true,
                })
            }
        };
        if let Some(obj) = value.as_object_mut() {
            obj.insert("bound".into(), json!(user_id.is_some()));
            obj.insert("user_id".into(), json!(user_id));
            obj.insert("shared".into(), json!(shared != 0));
            obj.insert("name".into(), json!(name));
        }
        devices.push(value);
    }

    AppResponse::ok(json!({ "server_time": now, "devices": devices })).into_response()
}

/// GET /api/flow/commands?device_id=&wait=
pub async fn commands(State(ctx): State<FlowCtx>, headers: HeaderMap, Query(q): Query<StateQuery>) -> Response {
    let authed = match authorize(&ctx, &headers).await {
        Ok(device_id) => device_id,
        Err(resp) => return resp,
    };

    let wait = q.wait.unwrap_or(0).min(25);
    let deadline = Instant::now() + Duration::from_secs(wait);
    loop {
        match take_commands(&ctx, &authed).await {
            Ok(cmds) if !cmds.is_empty() => {
                return AppResponse::ok(CommandsResponse { commands: cmds }).into_response();
            }
            Ok(_) => {}
            Err(resp) => return resp,
        }
        if Instant::now() >= deadline {
            return AppResponse::ok(CommandsResponse { commands: Vec::new() }).into_response();
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

/// POST /api/flow/takeover
///
/// - 普通设备发起：直接把 `pause` 排给在放这条 bvid 的设备
/// - **公用设备**发起：若目标设备属于某个用户（个人设备），不直接抢，
///   生成一条待确认请求，由该用户在自己的设备/后台确认后才排 `pause`
pub async fn takeover(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    payload: Result<Json<TakeoverRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };
    if let Err(resp) = authorize_read(&ctx, &headers, &session).await {
        return resp;
    }
    let bvid = req.bvid.clone().unwrap_or_default().trim().to_string();
    let room_id = req.room_id.filter(|id| *id > 0);
    if bvid.is_empty() && room_id.is_none() {
        return AppResponse::<()>::bad_request("bvid 或 room_id 必填").into_response();
    }

    let from_device = req
        .from_device_id
        .clone()
        .or_else(|| req.from.clone())
        .unwrap_or_default();
    let requester_shared: bool = if from_device.is_empty() {
        false
    } else {
        match sqlx::query_scalar::<_, i64>(
            "select shared from flow_devices where device_id = ?",
        )
        .bind(&from_device)
        .fetch_optional(&ctx.db)
        .await
        {
            Ok(flag) => flag.unwrap_or(0) != 0,
            Err(err) => return internal(err),
        }
    };

    // 调用者能"看到"的范围：设备 → 它所属账号；后台 → 登录账号。公用设备对所有人可见。
    let actor_owner: Option<i64> = if has_device_token(&headers) {
        match authorize(&ctx, &headers).await {
            Ok(me_device) => match device_owner(&ctx, &me_device).await {
                Ok(owner) => owner,
                Err(resp) => return resp,
            },
            Err(resp) => return resp,
        }
    } else {
        session.user().await.map(|user| *user.id())
    };

    let rows: Result<Vec<(String, Option<i64>, i64)>, sqlx::Error> = sqlx::query_as(
        "select s.device_id, d.user_id, coalesce(d.shared, 0) from flow_states s \
         left join flow_devices d on d.device_id = s.device_id \
         where (? <> '' and s.bvid = ?) or (? is not null and s.room_id = ?)",
    )
    .bind(&bvid)
    .bind(&bvid)
    .bind(room_id)
    .bind(room_id)
    .fetch_all(&ctx.db)
    .await;
    let rows = match rows {
        Ok(rows) => rows,
        Err(err) => return internal(err),
    };

    let now = now_millis();
    let mut targets: Vec<String> = Vec::new();
    let mut requests: Vec<PendingTakeover> = Vec::new();

    for (device_id, user_id, shared) in rows {
        if device_id == from_device {
            continue;
        }
        if let Some(want) = req.target_device_id.as_deref() {
            if !want.trim().is_empty() && want != device_id {
                continue;
            }
        }

        // 只能接管自己账号的设备或公用设备
        let visible = shared != 0
            || device_id == from_device
            || (actor_owner.is_some() && user_id == actor_owner);
        if !visible {
            continue;
        }

        // 公用设备 → 个人设备：需要本人确认
        let needs_confirm = requester_shared && user_id.is_some() && shared == 0;
        if needs_confirm {
            let existing: Result<Option<(i64, i64, i64)>, sqlx::Error> = sqlx::query_as(
                "select id, created_at, expires_at from flow_takeovers \
                 where from_device_id = ? and target_device_id = ? \
                   and status = 'pending' and expires_at > ? order by id desc limit 1",
            )
            .bind(&from_device)
            .bind(&device_id)
            .bind(now)
            .fetch_optional(&ctx.db)
            .await;

            let (id, created_at, expires_at) = match existing {
                Ok(Some(row)) => row,
                Ok(None) => {
                    let insert = sqlx::query(
                        "insert into flow_takeovers \
                         (bvid, room_id, from_device_id, target_device_id, user_id, status, created_at, expires_at) \
                         values (?, ?, ?, ?, ?, 'pending', ?, ?)",
                    )
                    .bind(&bvid)
                    .bind(room_id)
                    .bind(&from_device)
                    .bind(&device_id)
                    .bind(user_id)
                    .bind(now)
                    .bind(now + TAKEOVER_CONFIRM_TTL_MS)
                    .execute(&ctx.db)
                    .await;
                    match insert {
                        Ok(res) => (
                            res.last_insert_rowid(),
                            now,
                            now + TAKEOVER_CONFIRM_TTL_MS,
                        ),
                        Err(err) => return internal(err),
                    }
                }
                Err(err) => return internal(err),
            };

            requests.push(PendingTakeover {
                id,
                bvid: bvid.clone(),
                room_id,
                from_device_id: from_device.clone(),
                created_at,
                expires_at,
            });
        } else {
            if let Err(resp) = queue_pause(&ctx, &device_id).await {
                return resp;
            }
            targets.push(device_id);
        }
    }

    let queued = if targets.is_empty() {
        Vec::new()
    } else {
        vec!["pause".to_string()]
    };
    let status = if requests.is_empty() { "done" } else { "pending" };

    AppResponse::ok(TakeoverResponse {
        status: status.to_string(),
        matched: targets.len(),
        queued,
        targets,
        requests,
    })
    .into_response()
}

/// GET /healthz
pub async fn health(State(ctx): State<FlowCtx>) -> Response {
    let count: Result<i64, sqlx::Error> = sqlx::query_scalar("select count(*) from flow_devices")
        .fetch_one(&ctx.db)
        .await;

    let started = START.get_or_init(Instant::now);
    let body = HealthResponse {
        ok: count.is_ok(),
        devices: count.unwrap_or(0),
        uptime_sec: started.elapsed().as_secs(),
    };
    (StatusCode::OK, Json(body)).into_response()
}

// ── 设备匹配 ────────────────────────────────────────────────────────

const PAIRING_TTL_MS: i64 = 5 * 60 * 1000;

/// 公用设备接管时的确认有效期
const TAKEOVER_CONFIRM_TTL_MS: i64 = 60 * 1000;

async fn queue_pause(ctx: &FlowCtx, device_id: &str) -> Result<(), Response> {
    sqlx::query("insert into flow_commands (device_id, command, created_at) values (?, 'pause', ?)")
        .bind(device_id)
        .bind(now_millis())
        .execute(&ctx.db)
        .await
        .map(|_| ())
        .map_err(internal)
}

/// 某台设备当前待确认的接管请求（顺带把过期置为 expired）
async fn pending_for(ctx: &FlowCtx, device_id: &str) -> Result<Vec<PendingTakeover>, Response> {
    let now = now_millis();
    if let Err(err) = sqlx::query(
        "update flow_takeovers set status = 'expired', resolved_at = ? \
         where target_device_id = ? and status = 'pending' and expires_at <= ?",
    )
    .bind(now)
    .bind(device_id)
    .bind(now)
    .execute(&ctx.db)
    .await
    {
        return Err(internal(err));
    }

    let rows: Result<Vec<(i64, String, Option<i64>, String, i64, i64)>, sqlx::Error> = sqlx::query_as(
        "select id, bvid, room_id, from_device_id, created_at, expires_at from flow_takeovers \
         where target_device_id = ? and status = 'pending' order by id asc limit 8",
    )
    .bind(device_id)
    .fetch_all(&ctx.db)
    .await;

    match rows {
        Ok(rows) => Ok(rows
            .into_iter()
            .map(|(id, bvid, room_id, from_device_id, created_at, expires_at)| PendingTakeover {
                id,
                bvid,
                room_id,
                from_device_id,
                created_at,
                expires_at,
            })
            .collect()),
        Err(err) => Err(internal(err)),
    }
}

/// POST /api/flow/pairings —— 后台登录后生成 6 位匹配码（5 分钟有效）
pub async fn create_pairing(State(ctx): State<FlowCtx>, session: AuthSession) -> Response {
    let Some(user) = session.user().await else {
        return AppResponse::<()>::unauthorized("需要后台登录").into_response();
    };
    let user_id = user.id();
    let now = now_millis();
    let expires_at = now + PAIRING_TTL_MS;

    for _ in 0..8 {
        let code = pairing_code();
        let exists: Result<Option<i64>, sqlx::Error> = sqlx::query_scalar(
            "select id from flow_pairings where code = ? and status = 'pending' and expires_at > ?",
        )
        .bind(&code)
        .bind(now)
        .fetch_optional(&ctx.db)
        .await;

        match exists {
            Ok(Some(_)) => continue,
            Ok(None) => {
                if let Err(err) = sqlx::query(
                    "insert into flow_pairings (code, user_id, status, created_at, expires_at) \
                     values (?, ?, 'pending', ?, ?)",
                )
                .bind(&code)
                .bind(user_id)
                .bind(now)
                .bind(expires_at)
                .execute(&ctx.db)
                .await
                {
                    return internal(err);
                }
                return AppResponse::ok(PairingCreateResponse {
                    code,
                    expires_at,
                    expires_in: PAIRING_TTL_MS / 1000,
                })
                .into_response();
            }
            Err(err) => return internal(err),
        }
    }

    AppResponse::<()>::internal_error("生成匹配码失败，请重试").into_response()
}

/// GET /api/flow/pairings —— 当前账号最近 10 条匹配记录
pub async fn list_pairings(State(ctx): State<FlowCtx>, session: AuthSession) -> Response {
    let Some(user) = session.user().await else {
        return AppResponse::<()>::unauthorized("需要后台登录").into_response();
    };

    let rows: Result<Vec<PairingRow>, sqlx::Error> = sqlx::query_as(
        "select code, status, device_id, created_at, expires_at, claimed_at \
         from flow_pairings where user_id = ? order by id desc limit 10",
    )
    .bind(user.id())
    .fetch_all(&ctx.db)
    .await;

    match rows {
        Ok(rows) => {
            let now = now_millis();
            let list: Vec<serde_json::Value> = rows
                .into_iter()
                .map(|row| {
                    let status = if row.status == "pending" && row.expires_at <= now {
                        "expired".to_string()
                    } else {
                        row.status
                    };
                    json!({
                        "code": row.code,
                        "status": status,
                        "device_id": row.device_id,
                        "created_at": row.created_at,
                        "expires_at": row.expires_at,
                        "claimed_at": row.claimed_at,
                    })
                })
                .collect();
            AppResponse::ok(json!({ "pairings": list, "server_time": now })).into_response()
        }
        Err(err) => internal(err),
    }
}

/// POST /api/flow/pairings/claim —— 手机用匹配码把自己绑到后台账号
pub async fn claim_pairing(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    payload: Result<Json<ClaimRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };

    let device_id = match authorize(&ctx, &headers).await {
        Ok(device_id) => device_id,
        Err(resp) => return resp,
    };

    let code = req.code.trim().to_uppercase();
    if code.len() < 4 {
        return AppResponse::<()>::bad_request("匹配码不合法").into_response();
    }

    let now = now_millis();
    let row: Result<Option<(i64, i64)>, sqlx::Error> = sqlx::query_as(
        "select id, user_id from flow_pairings \
         where code = ? and status = 'pending' and expires_at > ? order by id desc limit 1",
    )
    .bind(&code)
    .bind(now)
    .fetch_optional(&ctx.db)
    .await;

    match row {
        Ok(None) => AppResponse::<()>::bad_request("匹配码无效或已过期").into_response(),
        Ok(Some((id, user_id))) => {
            if let Err(err) = sqlx::query(
                "update flow_pairings set status = 'claimed', device_id = ?, claimed_at = ? where id = ?",
            )
            .bind(&device_id)
            .bind(now)
            .bind(id)
            .execute(&ctx.db)
            .await
            {
                return internal(err);
            }
            if let Err(err) = sqlx::query("update flow_devices set user_id = ? where device_id = ?")
                .bind(user_id)
                .bind(&device_id)
                .execute(&ctx.db)
                .await
            {
                return internal(err);
            }
            AppResponse::ok(ClaimResponse {
                device_id,
                user_id,
                code,
            })
            .into_response()
        }
        Err(err) => internal(err),
    }
}

// ── 公用设备 / 接管确认 ─────────────────────────────────────────────

enum Actor {
    Device(String),
    User(i64),
}

async fn resolve_actor(
    ctx: &FlowCtx,
    headers: &HeaderMap,
    session: &AuthSession,
) -> Result<Actor, Response> {
    let has_token = headers
        .get("x-device-token")
        .and_then(|v| v.to_str().ok())
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);

    if has_token {
        return Ok(Actor::Device(authorize(ctx, headers).await?));
    }
    if let Some(user) = session.user().await {
        return Ok(Actor::User(*user.id()));
    }
    Err(AppResponse::<()>::unauthorized("需要设备 token 或后台登录").into_response())
}

/// PATCH /api/flow/devices/{device_id} —— 管理员标记公用设备 / 改名
pub async fn patch_device(
    State(ctx): State<FlowCtx>,
    session: AuthSession,
    Path(device_id): Path<String>,
    payload: Result<Json<DevicePatch>, JsonRejection>,
) -> Response {
    let Json(patch) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };
    let Some(user) = session.user().await else {
        return AppResponse::<()>::unauthorized("需要后台登录").into_response();
    };
    let me = *user.id();
    let meta = match load_device_meta(&ctx, &device_id).await {
        Ok(Some(meta)) => meta,
        Ok(None) => return AppResponse::<()>::not_found("设备不存在").into_response(),
        Err(resp) => return resp,
    };
    if !can_manage(&ctx, me, &meta).await {
        return AppResponse::<()>::forbidden("只能管理自己的设备或公用设备").into_response();
    }

    if let Some(shared) = patch.shared {
        if let Err(err) = sqlx::query("update flow_devices set shared = ? where device_id = ?")
            .bind(if shared { 1 } else { 0 })
            .bind(&device_id)
            .execute(&ctx.db)
            .await
        {
            return internal(err);
        }
    }
    if let Some(name) = patch.name.as_deref() {
        if let Err(err) = sqlx::query("update flow_devices set name = ? where device_id = ?")
            .bind(name)
            .bind(&device_id)
            .execute(&ctx.db)
            .await
        {
            return internal(err);
        }
    }
    if let Some(model) = patch.model.as_deref() {
        if let Err(err) = sqlx::query("update flow_devices set model = ? where device_id = ?")
            .bind(model)
            .bind(&device_id)
            .execute(&ctx.db)
            .await
        {
            return internal(err);
        }
    }

    let row: Result<Option<(String, Option<i64>, i64, String, Option<String>, i64, Option<i64>)>, sqlx::Error> =
        sqlx::query_as(
            "select device_id, user_id, shared, name, model, created_at, last_seen_at \
             from flow_devices where device_id = ?",
        )
        .bind(&device_id)
        .fetch_optional(&ctx.db)
        .await;

    match row {
        Ok(Some((device_id, user_id, shared, name, model, created_at, last_seen_at))) => {
            AppResponse::ok(json!({
                "device_id": device_id,
                "user_id": user_id,
                "shared": shared != 0,
                "name": name,
                "model": model,
                "created_at": created_at,
                "last_seen_at": last_seen_at,
            }))
            .into_response()
        }
        Ok(None) => AppResponse::<()>::not_found("设备不存在").into_response(),
        Err(err) => internal(err),
    }
}

/// GET /api/flow/takeovers?device_id=&status= —— 待确认（或历史）接管请求
pub async fn list_takeovers(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    Query(q): Query<TakeoverQuery>,
) -> Response {
    let actor = match resolve_actor(&ctx, &headers, &session).await {
        Ok(actor) => actor,
        Err(resp) => return resp,
    };
    let now = now_millis();
    let status_filter = q.status.as_deref().unwrap_or("pending").to_string();

    let rows: Result<Vec<TakeoverRow>, sqlx::Error> = match &actor {
        Actor::Device(device_id) => {
            if let Some(want) = q.device_id.as_deref() {
                if !want.trim().is_empty() && want != device_id {
                    return AppResponse::<()>::unauthorized("设备 token 与 device_id 不匹配")
                        .into_response();
                }
            }
            let _ = sqlx::query(
                "update flow_takeovers set status = 'expired', resolved_at = ? \
                 where target_device_id = ? and status = 'pending' and expires_at <= ?",
            )
            .bind(now)
            .bind(device_id)
            .bind(now)
            .execute(&ctx.db)
            .await;

            sqlx::query_as(
                "select id, bvid, room_id, from_device_id, target_device_id, user_id, status, created_at, expires_at \
                 from flow_takeovers where target_device_id = ? and status = ? order by id desc limit 20",
            )
            .bind(device_id)
            .bind(&status_filter)
            .fetch_all(&ctx.db)
            .await
        }
        Actor::User(user_id) => {
            let _ = sqlx::query(
                "update flow_takeovers set status = 'expired', resolved_at = ? \
                 where user_id = ? and status = 'pending' and expires_at <= ?",
            )
            .bind(now)
            .bind(*user_id)
            .bind(now)
            .execute(&ctx.db)
            .await;

            sqlx::query_as(
                "select id, bvid, room_id, from_device_id, target_device_id, user_id, status, created_at, expires_at \
                 from flow_takeovers where user_id = ? and status = ? order by id desc limit 20",
            )
            .bind(user_id)
            .bind(&status_filter)
            .fetch_all(&ctx.db)
            .await
        }
    };

    match rows {
        Ok(rows) => {
            let list: Vec<serde_json::Value> = rows
                .into_iter()
                .map(|r| {
                    json!({
                        "id": r.id,
                        "bvid": r.bvid,
                        "room_id": r.room_id,
                        "from_device_id": r.from_device_id,
                        "target_device_id": r.target_device_id,
                        "user_id": r.user_id,
                        "status": r.status,
                        "created_at": r.created_at,
                        "expires_at": r.expires_at,
                    })
                })
                .collect();
            AppResponse::ok(json!({ "takeovers": list, "server_time": now })).into_response()
        }
        Err(err) => internal(err),
    }
}

async fn decide_takeover(
    ctx: &FlowCtx,
    headers: &HeaderMap,
    session: &AuthSession,
    id: i64,
    approve: bool,
) -> Response {
    let actor = match resolve_actor(ctx, headers, session).await {
        Ok(actor) => actor,
        Err(resp) => return resp,
    };

    let row: Result<Option<TakeoverRow>, sqlx::Error> = sqlx::query_as(
        "select id, bvid, room_id, from_device_id, target_device_id, user_id, status, created_at, expires_at \
         from flow_takeovers where id = ?",
    )
    .bind(id)
    .fetch_optional(&ctx.db)
    .await;

    let row = match row {
        Ok(Some(row)) => row,
        Ok(None) => return AppResponse::<()>::not_found("接管请求不存在").into_response(),
        Err(err) => return internal(err),
    };

    let allowed = match &actor {
        Actor::Device(device_id) => device_id == &row.target_device_id,
        Actor::User(user_id) => row.user_id == Some(*user_id),
    };
    if !allowed {
        return AppResponse::<()>::unauthorized("只有播放方可以确认这条接管").into_response();
    }

    let now = now_millis();
    if row.status != "pending" {
        return AppResponse::<()>::bad_request("该请求已处理").into_response();
    }
    if row.expires_at <= now {
        let _ = sqlx::query("update flow_takeovers set status = 'expired', resolved_at = ? where id = ?")
            .bind(now)
            .bind(id)
            .execute(&ctx.db)
            .await;
        return AppResponse::<()>::bad_request("该请求已过期").into_response();
    }

    let next_status = if approve { "approved" } else { "rejected" };
    if let Err(err) = sqlx::query(
        "update flow_takeovers set status = ?, resolved_at = ? where id = ? and status = 'pending'",
    )
    .bind(next_status)
    .bind(now)
    .bind(id)
    .execute(&ctx.db)
    .await
    {
        return internal(err);
    }

    if approve {
        if let Err(resp) = queue_pause(ctx, &row.target_device_id).await {
            return resp;
        }
    }

    AppResponse::ok(json!({
        "id": id,
        "status": next_status,
        "bvid": row.bvid,
        "target_device_id": row.target_device_id,
    }))
    .into_response()
}

/// POST /api/flow/takeovers/{id}/approve
pub async fn approve_takeover(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    Path(id): Path<i64>,
) -> Response {
    decide_takeover(&ctx, &headers, &session, id, true).await
}

/// POST /api/flow/takeovers/{id}/reject
pub async fn reject_takeover(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    Path(id): Path<i64>,
) -> Response {
    decide_takeover(&ctx, &headers, &session, id, false).await
}

/// DELETE /api/flow/devices/{device_id}
///
/// 允许：本机自我删除（设备 token == device_id）/ 管理员 / 设备所有者 / 公用设备管理
pub async fn delete_device(
    State(ctx): State<FlowCtx>,
    headers: HeaderMap,
    session: AuthSession,
    Path(device_id): Path<String>,
) -> Response {
    let self_token = if has_device_token(&headers) {
        authorize(&ctx, &headers).await.ok()
    } else {
        None
    };

    let allowed = if self_token.as_deref() == Some(device_id.as_str()) {
        true
    } else {
        match session.user().await {
            Some(user) => {
                let me = *user.id();
                match load_device_meta(&ctx, &device_id).await {
                    Ok(Some(meta)) => can_manage(&ctx, me, &meta).await,
                    Ok(None) => return AppResponse::<()>::not_found("设备不存在").into_response(),
                    Err(resp) => return resp,
                }
            }
            None => false,
        }
    };

    if !allowed {
        return AppResponse::<()>::forbidden("只能删除自己的设备或公用设备").into_response();
    }

    let statements: [(&str, bool); 3] = [
        ("delete from flow_states where device_id = ?", false),
        ("delete from flow_commands where device_id = ?", false),
        (
            "delete from flow_takeovers where target_device_id = ? or from_device_id = ?",
            true,
        ),
    ];
    for (sql, bind_twice) in statements {
        let query = sqlx::query(sql).bind(&device_id);
        let query = if bind_twice {
            query.bind(&device_id)
        } else {
            query
        };
        if let Err(err) = query.execute(&ctx.db).await {
            return internal(err);
        }
    }

    if let Err(err) = sqlx::query("delete from flow_devices where device_id = ?")
        .bind(&device_id)
        .execute(&ctx.db)
        .await
    {
        return internal(err);
    }

    AppResponse::ok(json!({ "deleted": true, "device_id": device_id })).into_response()
}