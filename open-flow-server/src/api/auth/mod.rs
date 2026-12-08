use axum::{
    Router,
    http::StatusCode,
    response::{IntoResponse, Redirect},
    routing::{get, post},
};

use crate::authentication::backend::AuthSession;
use crate::authentication::model::credentials::Credentials;
pub mod model;

pub fn router() -> Router<()> {
    Router::new()
        .route("/api/auth/me", get(self::get::me))
        .route("/api/auth/login", post(self::post::login))
        .route("/api/auth/logout", get(self::get::logout))
}

mod post {
    use axum::Json;
    use axum_login::AuthzBackend;
use tracing::debug;

    use crate::api::{auth::model::login_response::LoginResponse, response::AppResponse};

use super::*;

    pub async fn login(
        auth_session: AuthSession,
        Json(creds): Json<Credentials>,
    ) -> impl IntoResponse {
        debug!("Starting authentication");

        let user = match auth_session.authenticate(creds.clone()).await {
            Ok(Some(user)) => {
                debug!("Authentication successful");
                user
            }
            Ok(None) => {
                debug!("Invalid credentials");
                return StatusCode::UNAUTHORIZED.into_response();
            }
            Err(err) => {
                tracing::error!("Authentication error: {err:?}");
                return StatusCode::INTERNAL_SERVER_ERROR.into_response();
            }
        };

        debug!("Starting session login");

        if let Err(err) = auth_session.login(&user).await {
            tracing::error!("Login session error: {err:?}");
            return StatusCode::INTERNAL_SERVER_ERROR.into_response();
        }

        debug!("Session login successful");
        debug!("Redirecting to /");

        let backend = auth_session.backend();

        match backend.get_group_permissions(&user).await {
            Ok(res) => {
                let res: LoginResponse = LoginResponse::new(user.id().clone(), user.username, res);
                AppResponse::ok(res).into_response()
            }
            Err(err) => {
                let err_msg = format!("get group permissions failed: {}", err);
                AppResponse::bad_request(err_msg).into_response()
            }
        }
    }
}

mod get {
    use axum_login::AuthzBackend;

    use crate::api::{auth::model::login_response::LoginResponse, response::AppResponse};

    use super::*;

    pub async fn me(auth_session: AuthSession) -> impl IntoResponse {
        let backend = auth_session.backend();
        match auth_session.user().await {
            Some(user) => match backend.get_group_permissions(&user).await {
                Ok(res) => {
                    let res: LoginResponse =
                        LoginResponse::new(user.id().clone(), user.username, res);
                    AppResponse::ok(res).into_response()
                }
                Err(err) => {
                    let err_msg = format!("get group permissions failed: {}", err);
                    AppResponse::bad_request(err_msg).into_response()
                }
            },

            None => AppResponse::unauthorized("session is none").into_response(),
        }
    }

    pub async fn logout(auth_session: AuthSession) -> impl IntoResponse {
        match auth_session.logout().await {
            Ok(_) => Redirect::to("/login").into_response(),
            Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
        }
    }
}
