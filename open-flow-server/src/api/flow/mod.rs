use axum::{
    Router,
    routing::{get, patch, post},
};

use crate::config::setting::FlowConfig;

pub mod handler;
pub mod live;
pub mod model;

/// 流转相关路由。设备用 `X-Device-Token` 鉴权，不占用后台的 session 体系。
pub fn router(db: sqlx::SqlitePool, config: &FlowConfig) -> Router<()> {
    let ctx = handler::FlowCtx {
        db,
        register_secret: config.register_secret.clone(),
    };

    Router::new()
        .route("/healthz", get(handler::health))
        // 后台页面的实时通道：有变化就推一条，页面自己重拉对应接口
        .route("/api/flow/ws", get(live::ws))
        .route("/api/flow/devices/register", post(handler::register))
        .route("/api/flow/devices", get(handler::list_devices))
        .route(
            "/api/flow/devices/{device_id}",
            patch(handler::patch_device).delete(handler::delete_device),
        )
        .route(
            "/api/flow/pairings",
            get(handler::list_pairings).post(handler::create_pairing),
        )
        .route("/api/flow/pairings/claim", post(handler::claim_pairing))
        .route("/api/flow/state", post(handler::upload).get(handler::get_state))
        .route("/api/flow/commands", get(handler::commands))
        .route("/api/flow/takeover", post(handler::takeover))
        .route("/api/flow/takeovers", get(handler::list_takeovers))
        .route(
            "/api/flow/takeovers/{id}/approve",
            post(handler::approve_takeover),
        )
        .route(
            "/api/flow/takeovers/{id}/reject",
            post(handler::reject_takeover),
        )
        .with_state(ctx)
}