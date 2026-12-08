use axum::{http::StatusCode, response::IntoResponse, routing::get, Router};

use crate::authentication::backend::AuthSession;

pub fn router() -> Router<()> {
    Router::new().route("/", get(self::get::protected))
}

mod get {

    use axum_login::AuthzBackend;
    use crate::api::{auth::model::login_response::LoginResponse, response::AppResponse};

    use super::*;

    pub async fn protected(auth_session: AuthSession) -> impl IntoResponse {

    }
}
