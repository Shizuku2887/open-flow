//! 初始化引导（首次启动设置管理员密码）。
//!
//! 只在「项目管理员还没配置密码」时开放：`app_settings` 里没有
//! `admin_password_set` 标记就算未配置。网页 `/setup` 页面对应这里，
//! 它必须在任何人登录之前就能调通，所以不挂 require 层。
//!
//! 两个接口：
//! - `GET  /api/setup/status` 给前端判断要不要拦截到引导页；
//! - `POST /api/setup`        真正设置管理员密码（只能用一次）。
//!
//! 这里只做 HTTP：业务在 `application::setup`，规则在 `domain::account`。

mod handler;
mod model;

use axum::{
    Router,
    routing::{get, post},
};
use sqlx::SqlitePool;

use crate::application::setup::SetupService;

pub fn router(db: SqlitePool) -> Router<()> {
    Router::new()
        .route("/api/setup/status", get(handler::status))
        .route("/api/setup", post(handler::submit))
        .with_state(SetupService::new(db))
}
