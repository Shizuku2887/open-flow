use super::{auth, flow::{self}, setup, users};
use axum::http::{Method, header};
use axum_login::AuthManagerLayerBuilder;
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
        let auth_layer = AuthManagerLayerBuilder::new(backend.clone(), session_layer).build();

        // 流转 API 自己用 X-Device-Token 鉴权，不占 session；
        // 用户管理接口在 users.rs 里自查 restricted.read（superusers 组）。
        let flow_router = flow::router(self.db.clone(), &self.flow);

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

        let app = auth::router(backend)
            .merge(flow_router)
            .merge(users::router(self.db.clone()))
            // 初始化引导不挂登录：必须能在任何登录之前调用
            .merge(setup::router(self.db.clone()))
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