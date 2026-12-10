//! 登录 / 登出 / 当前用户的 HTTP 入口：解析参数、映射错误、建/清会话。

use axum::{
    Json,
    extract::{State, rejection::JsonRejection},
    response::{IntoResponse, Response},
};
use serde_json::json;
use tracing::debug;

use crate::api::auth::model::LoginResponse;
use crate::api::response::AppResponse;
use crate::application::auth::{AuthError, AuthService};
use crate::authentication::backend::AuthSession;
use crate::authentication::model::credentials::Credentials;

/// 登录：校验凭据 → 建会话 → 回账号与权限
pub async fn login(
    State(service): State<AuthService>,
    auth_session: AuthSession,
    payload: Result<Json<Credentials>, JsonRejection>,
) -> Response {
    let Json(credentials) = match payload {
        Ok(json) => json,
        Err(err) => {
            return AppResponse::<()>::bad_request(format!("参数解析失败：{err}")).into_response();
        }
    };

    let authenticated = match service.sign_in(credentials).await {
        Ok(authenticated) => authenticated,
        Err(err) => return error_response(err),
    };

    if let Err(err) = auth_session.login(&authenticated.user).await {
        tracing::error!("建立会话失败: {err:?}");
        return AppResponse::<()>::internal_error("建立会话失败").into_response();
    }

    debug!(user_id = *authenticated.user.id(), "登录成功");

    AppResponse::ok(LoginResponse::new(
        *authenticated.user.id(),
        authenticated.user.username.clone(),
        authenticated.permissions,
    ))
    .into_response()
}

/// 当前登录态。前端路由守卫用它判断要不要去登录页。
pub async fn me(State(service): State<AuthService>, auth_session: AuthSession) -> Response {
    let Some(user) = auth_session.user().await else {
        return AppResponse::<()>::unauthorized("未登录").into_response();
    };

    match service.permissions_of(&user).await {
        Ok(permissions) => AppResponse::ok(LoginResponse::new(
            *user.id(),
            user.username.clone(),
            permissions,
        ))
        .into_response(),
        Err(err) => error_response(err),
    }
}

/// 登出：清掉服务端会话，前端自己清本地状态
pub async fn logout(auth_session: AuthSession) -> Response {
    match auth_session.logout().await {
        // Ok(Some(user)) = 原来确实有会话；Ok(None) = 本来就没登录，都算登出成功
        Ok(_) => AppResponse::ok(json!({ "logged_out": true })).into_response(),
        Err(err) => {
            tracing::error!("退出登录失败: {err:?}");
            AppResponse::<()>::internal_error("退出登录失败").into_response()
        }
    }
}

/// 用例错误 -> HTTP 响应
fn error_response(err: AuthError) -> Response {
    match err {
        AuthError::InvalidCredentials => {
            AppResponse::<()>::unauthorized("用户名或密码不正确").into_response()
        }
        AuthError::Backend(err) => {
            tracing::error!("登录失败: {err:?}");
            AppResponse::<()>::internal_error("登录失败，请稍后再试").into_response()
        }
    }
}
