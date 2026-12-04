use std::fs;

use sqlx::{Sqlite, SqlitePool, migrate::MigrateDatabase, sqlite::SqlitePoolOptions};
use tracing::{info};
use crate::config::setting::DatabaseConfig;

pub async fn init(db_info: DatabaseConfig) -> Result<SqlitePool, Box<dyn std::error::Error>> {

    fs::create_dir_all("data")?;

    if !Sqlite::database_exists(&db_info.url).await? {
        info!("Database creating: {}", &db_info.url);
        Sqlite::create_database(&db_info.url).await?;
        info!("Database created successfully!");
    }

    let pool = SqlitePoolOptions::new()
        .max_connections(db_info.max_connections)
        .connect(&db_info.url)
        .await?;

    info!("Database initialized successfully!");

    Ok(pool)
}