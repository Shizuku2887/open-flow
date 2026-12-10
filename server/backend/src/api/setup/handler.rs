//! 初始化引导的 HTTP 入口：只负责解析参数、映射错误、建立会话。

use axum::{
    Json,
    extract::{State, rejection::JsonRejection},
    response::{IntoResponse, Response},
};
use axum_login::AuthzBackend;

use crate::api::auth::model::login_response::LoginResponse;
use crate::api::response::AppResponse;
use crate::api::setup::model::{SetupRequest, SetupStatusResponse};
use crate::application::setup::{SetupError, SetupInput, SetupService};
use crate::authentication::backend::AuthSession;

/// 前端要不要把用户拦到引导页
pub async fn status(State(service): State<SetupService>) -> Response {
    match service.status().await {
        Ok(status) => AppResponse::ok(SetupStatusResponse::from(status)).into_response(),
        Err(err) => error_response(err),
    }
}

/// 设置管理员密码。成功后直接建立会话，省掉一次登录输入。
pub async fn submit(
    State(service): State<SetupService>,
    auth_session: AuthSession,
    payload: Result<Json<SetupRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => {
            return AppResponse::<()>::bad_request(format!("参数解析失败：{err}")).into_response();
        }
    };

    let outcome = match service
        .provision(SetupInput {
            username: req.username,
            password: req.password,
        })
        .await
    {
        Ok(outcome) => outcome,
        Err(err) => return error_response(err),
    };

    tracing::info!(
        user_id = *outcome.user.id(),
        username = %outcome.user.username,
        created = outcome.created,
        "初始化引导：管理员密码已设置"
    );

    // 直接把管理员登进去
    if let Err(err) = auth_session.login(&outcome.user).await {
        tracing::error!("初始化后建立会话失败: {err:?}");
        // 密码已经写好了，这里只是没能自动登录，让前端去登录页
        return AppResponse::bad_request("管理员密码已设置，请用新密码登录").into_response();
    }

    let backend = auth_session.backend();
    match backend.get_group_permissions(&outcome.user).await {
        Ok(permission) => {
            let res = LoginResponse::new(
                *outcome.user.id(),
                outcome.user.username.clone(),
                permission,
            );
            AppResponse::ok(res).into_response()
        }
        Err(err) => AppResponse::bad_request(format!("管理员密码已设置，但读取权限失败：{err}"))
            .into_response(),
    }
}

/// 用例错误 -> HTTP 响应
fn error_response(err: SetupError) -> Response {
    match err {
        SetupError::AlreadyConfigured => {
            AppResponse::<()>::conflict("初始化已经完成，修改密码请登录后到 用户管理 操作")
                .into_response()
        }
        SetupError::Rule(rule) => AppResponse::<()>::bad_request(rule.to_string()).into_response(),
        SetupError::Hashing(msg) => AppResponse::<()>::internal_error(msg).into_response(),
        SetupError::Storage(err) => {
            AppResponse::<()>::internal_error(err.to_string()).into_response()
        }
        SetupError::Internal(msg) => AppResponse::<()>::internal_error(msg).into_response(),
    }
}
