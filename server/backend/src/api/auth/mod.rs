//! 登录、登出、当前用户。
//!
//! 只做 HTTP：参数解析、错误映射、session cookie。
//! 凭据校验和权限查询在 `application::auth`，账号/权限模型在 `authentication`。

mod handler;
pub mod model;

use axum::{
    Router,
    routing::{get, post},
};

use crate::application::auth::AuthService;
use crate::authentication::backend::Backend;

pub fn router(backend: Backend) -> Router<()> {
    Router::new()
        .route("/api/auth/me", get(handler::me))
        .route("/api/auth/login", post(handler::login))
        .route("/api/auth/logout", get(handler::logout))
        .with_state(AuthService::new(backend))
}
