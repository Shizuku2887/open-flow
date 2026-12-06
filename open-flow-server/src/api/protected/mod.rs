use axum::{http::StatusCode, response::IntoResponse, routing::get, Router};

use crate::authentication::backend::AuthSession;

pub fn router() -> Router<()> {
    Router::new().route("/", get(self::get::protected))
}

mod get {
    use super::*;

    pub async fn protected(auth_session: AuthSession) -> impl IntoResponse {
        match auth_session.user().await {
            Some(user) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),

            None => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
        }
    }
}
