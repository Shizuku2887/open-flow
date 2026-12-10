use super::{auth, flow::{self}, protected, restricted, users};
use axum::http::{Method, StatusCode, header};
use axum_login::{
    AuthManagerLayerBuilder,
    require::{PermissionsPredicate, RedirectHandler, Require, SimpleResponseHandler},
};
use sqlx::SqlitePool;
use tower_http::cors::CorsLayer;
use tower_sessions::{Expiry, MemoryStore, SessionManagerLayer, cookie::time::Duration};
use tracing::info;

use crate::{
    authentication::backend::Backend, config::setting::{DatabaseConfig, FlowConfig, ServerConfig}, infrastructure::database,
};

pub struct App {
    db: SqlitePool,
    flow: FlowConfig,
}

impl App {
    pub async fn new(database_config: &DatabaseConfig, flow_config: &FlowConfig) -> Result<Self, Box<dyn std::error::Error>> {
        let db = database::init(database_config).await?;

        Ok(Self { db, flow: flow_config.clone() })
    }

    pub async fn serve(self, server: ServerConfig) -> Result<(), Box<dyn std::error::Error>> {
        let session_store = MemoryStore::default();
        let session_layer = SessionManagerLayer::new(session_store)
            .with_secure(false)
            .with_expiry(Expiry::OnInactivity(Duration::days(1)));

        let backend = Backend::new(self.db.clone());
        let auth_layer = AuthManagerLayerBuilder::new(backend, session_layer).build();

        // 流转 API 自己用 X-Device-Token 鉴权，不挂 session 的 require 层
        let flow_router = flow::router(self.db.clone(), &self.flow);

        let unauthorized_handler = SimpleResponseHandler::text(StatusCode::FORBIDDEN, "Forbidden");

        let restricted_require = Require::<Backend>::builder()
            .decision(PermissionsPredicate::new().with_permissions(["restricted.read"]))
            .unauthenticated(RedirectHandler::new().login_url("/login"))
            .unauthorized(unauthorized_handler.clone())
            .build();

        let protected_require = Require::<Backend>::builder()
            .decision(PermissionsPredicate::new().with_permissions(["protected.read"]))
            .unauthenticated(RedirectHandler::new().login_url("/login"))
            .unauthorized(unauthorized_handler)
            .build();

        let cors = CorsLayer::new()
            .allow_origin([
                "http://localhost:2233".parse().unwrap(),
                "http://127.0.0.1:2233".parse().unwrap(),
            ])
            .allow_methods([
                Method::GET,
                Method::POST,
                Method::PUT,
                Method::PATCH,
                Method::DELETE,
                Method::OPTIONS,
            ])
            .allow_headers([
                header::CONTENT_TYPE,
                header::ACCEPT,
            ])
            .allow_credentials(true);

        let app = restricted::router()
            .route_layer(restricted_require)
            .merge(protected::router())
            .route_layer(protected_require)
            .merge(auth::router())
            .merge(flow_router)
            .merge(users::router(self.db.clone()))
            .layer(auth_layer)
            .layer(cors);

        let addr = [server.host, server.port].join(":");
        let listener = tokio::net::TcpListener::bind(&addr).await?;

        info!("Serve run successfully");
        info!("Serve run on {}",&addr);

        axum::serve(listener, app).await?;

        Ok(())
    }
}
