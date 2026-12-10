use serde::{Deserialize, Serialize};

/// 设备上报的状态。字段与 `open-flow-app` 的采集端一一对应（snake_case 落网）。
#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct FlowStatePayload {
    pub device_id: String,
    /// 采集时刻，epoch 秒（可带小数）
    pub ts: f64,
    /// 单调递增，服务端按它丢弃旧包
    pub seq: i64,
    #[serde(default)]
    pub app: String,
    #[serde(default)]
    pub active: bool,
    #[serde(default)]
    pub play_state: i32,
    #[serde(default)]
    pub position_ms: i64,
    /// 原始锚点 elapsedRealtime（仅调试）
    #[serde(default)]
    pub updated_ms: i64,
    #[serde(default)]
    pub speed: f64,
    #[serde(default)]
    pub dur_sec: i64,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub media_id: Option<String>,
    #[serde(default)]
    pub bvid: Option<String>,
    #[serde(default)]
    pub cid: Option<String>,
    #[serde(default = "one_i32")]
    pub p: i32,
    #[serde(default = "one_i32")]
    pub page_count: i32,
    #[serde(default)]
    pub part_name: Option<String>,
    #[serde(default)]
    pub confidence: Option<String>,
    #[serde(default)]
    pub seekable: bool,
    /// 是否直播
    #[serde(default)]
    pub live: bool,
    /// 直播房间号（直播时 bvid/cid 为空）
    #[serde(default)]
    pub room_id: Option<i64>,
    /// 设备的内网 IP（路由器抓包提示按这个匹配设备）
    #[serde(default)]
    pub lan_ip: Option<String>,
}

fn one_i32() -> i32 {
    1
}

impl FlowStatePayload {
    pub fn is_playing(&self) -> bool {
        self.play_state == 3
    }

    /// docs/API.md §5：服务端按 ts 补偿到「此刻」的秒数。
    pub fn position_sec_at(&self, now: f64) -> f64 {
        let base = self.position_ms as f64 / 1000.0;
        if !self.active {
            return base.max(0.0);
        }
        let rate = if self.is_playing() { self.speed } else { 0.0 };
        (base + (now - self.ts) * rate).max(0.0)
    }
}

#[derive(Debug, Deserialize)]
pub struct RegisterRequest {
    pub device_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub model: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct RegisterResponse {
    pub device_id: String,
    pub token: String,
    pub server_time: f64,
}

#[derive(Debug, Serialize)]
pub struct UploadResponse {
    pub server_time: f64,
    pub accepted: bool,
    pub seq: i64,
    pub commands: Vec<String>,
    /// 这台设备作为「被接管方」时，等待本人确认的请求
    pub pending: Vec<PendingTakeover>,
}

#[derive(Debug, Serialize)]
pub struct CommandsResponse {
    pub commands: Vec<String>,
}

/// 路由器抓包上报的直播提示（LAN 内 IP → 当前正在看的直播间）
#[derive(Debug, Deserialize)]
pub struct LiveHintRequest {
    #[serde(default)]
    pub ip: Option<String>,
    pub room_id: i64,
    #[serde(default)]
    pub source: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct TakeoverRequest {
    #[serde(default)]
    pub bvid: Option<String>,
    /// 直播房间号（与 bvid 二选一）
    #[serde(default)]
    pub room_id: Option<i64>,
    /// 发起方设备（公用设备接管时据此判断是否需要确认）
    #[serde(default)]
    pub from_device_id: Option<String>,
    /// 兼容字段：等同于 from_device_id
    #[serde(default)]
    pub from: Option<String>,
    #[serde(default)]
    pub target_device_id: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct TakeoverResponse {
    /// done = 已直接通知源端暂停；pending = 公用设备发起，等待对方确认
    pub status: String,
    pub matched: usize,
    pub queued: Vec<String>,
    pub targets: Vec<String>,
    pub requests: Vec<PendingTakeover>,
}

/// 公用设备发起的接管请求（等待播放方确认）
#[derive(Debug, Clone, Serialize)]
pub struct PendingTakeover {
    pub id: i64,
    pub bvid: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub room_id: Option<i64>,
    pub from_device_id: String,
    pub created_at: i64,
    pub expires_at: i64,
}

#[derive(Debug, Deserialize)]
pub struct DevicePatch {
    #[serde(default)]
    pub shared: Option<bool>,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub model: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct TakeoverQuery {
    pub device_id: Option<String>,
    pub status: Option<String>,
}

#[derive(Debug, sqlx::FromRow)]
pub struct TakeoverRow {
    pub id: i64,
    pub bvid: String,
    pub room_id: Option<i64>,
    pub from_device_id: String,
    pub target_device_id: String,
    pub user_id: Option<i64>,
    pub status: String,
    pub created_at: i64,
    pub expires_at: i64,
}

#[derive(Debug, Deserialize)]
pub struct StateQuery {
    pub device_id: Option<String>,
    pub wait: Option<u64>,
}

#[derive(Debug, Serialize)]
pub struct HealthResponse {
    pub ok: bool,
    pub devices: i64,
    pub uptime_sec: u64,
}

/// 设备行（鉴权用）
#[derive(Debug, sqlx::FromRow)]
pub struct DeviceRow {
    pub device_id: String,
    pub token: String,
}

// ── 设备匹配 ─────────────────────────────────────────────────────────

#[derive(Debug, Serialize)]
pub struct PairingCreateResponse {
    pub code: String,
    pub expires_at: i64,
    pub expires_in: i64,
}

#[derive(Debug, Deserialize)]
pub struct ClaimRequest {
    pub code: String,
}

#[derive(Debug, Serialize)]
pub struct ClaimResponse {
    pub device_id: String,
    pub user_id: i64,
    pub code: String,
}

#[derive(Debug, Serialize, sqlx::FromRow)]
pub struct PairingRow {
    pub code: String,
    pub status: String,
    pub device_id: Option<String>,
    pub created_at: i64,
    pub expires_at: i64,
    pub claimed_at: Option<i64>,
}