use serde::Deserialize;

#[derive(Debug, Deserialize)]
pub struct Settings {
    pub server: ServerConfig,
    pub database: DatabaseConfig,
    pub redis: RedisConfig,
    pub logging: LoggingConfig,
    pub crawler: CrawlerConfig,
    pub storage: StorageConfig,
    #[serde(default)]
    pub flow: FlowConfig,
}

/// 流转（OpenFlow）配置
#[derive(Debug, Deserialize, Clone, Default)]
pub struct FlowConfig {
    /// 设备注册口令；留空表示局域网内免口令注册
    #[serde(default)]
    pub register_secret: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct ServerConfig {
    pub host: String,
    pub port: String,
}

#[derive(Debug, Deserialize)]
pub struct DatabaseConfig {
    pub url: String,
    pub max_connections: u32,
}

#[derive(Debug, Deserialize)]
pub struct RedisConfig {
    pub url: String,
}

#[derive(Debug, Deserialize)]
pub struct LoggingConfig {
    pub level: String,
}

#[derive(Debug, Deserialize)]
pub struct CrawlerConfig {
    pub timeout_secs: u64,
    pub max_concurrency: usize,
}

#[derive(Debug, Deserialize)]
pub struct StorageConfig {
    pub image_dir: String,
}