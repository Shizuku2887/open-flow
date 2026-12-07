use axum::{http::StatusCode, response::IntoResponse, routing::get, Router};

use crate::authentication::backend::AuthSession;

pub fn router() -> Router<()> {
    Router::new().route("/", get(self::get::protected))
}

mod get {

    use axum_login::AuthzBackend;
    use crate::api::response::AppResponse;

    use super::*;

    pub async fn protected(auth_session: AuthSession) -> impl IntoResponse {
        let backend = auth_session.backend();
        match auth_session.user().await {
            Some(user) => {
                match backend.get_group_permissions(&user).await {
                    Ok(res) => {
                        AppResponse::ok(res).into_response()
                    },
                    Err(err) => {
                        let err_msg = format!("get group permissions failed: {}",err);
                        AppResponse::bad_request(err_msg).into_response()
                    },
                } 
                
            },

            None => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
        }
    }
}
