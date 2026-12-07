use axum::{
    Router,
    http::StatusCode,
    response::{IntoResponse, Redirect},
    routing::{get, post},
};

use crate::authentication::backend::AuthSession;
use crate::authentication::model::credentials::Credentials;

pub fn router() -> Router<()> {
    Router::new()
        .route("/login", post(self::post::login))
        .route("/logout", get(self::get::logout))
}

mod post {
    use axum::Json;
    use tracing::{debug};
    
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
    
        Redirect::to("/").into_response()
    }
}

mod get {
    use super::*;

    pub async fn logout(auth_session: AuthSession) -> impl IntoResponse {
        match auth_session.logout().await {
            Ok(_) => Redirect::to("/login").into_response(),
            Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
        }
    }
}
