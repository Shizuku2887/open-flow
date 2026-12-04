use axum::{Router, routing::get};

use crate::state::AppState;

pub async fn init(state: AppState) -> Result<Router,axum::Error> {
    let app = Router::new()
                        .route("/", get(|| async { "Hello, World!" }))
                        .with_state(state);
    Ok(app)
}