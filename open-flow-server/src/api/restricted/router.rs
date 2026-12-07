use axum::Router;

pub fn router() -> Router<()> {
    Router::new().route("/restricted", get(self::get::restricted))
}