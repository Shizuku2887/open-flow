use std::fs;
use crate::config::setting::DatabaseConfig;
use sqlx::{Sqlite, SqlitePool, migrate::MigrateDatabase, sqlite::SqlitePoolOptions};
use tracing::info;

pub async fn init(db_info: &DatabaseConfig) -> Result<SqlitePool, Box<dyn std::error::Error>> {

    fs::create_dir_all("data")?;

    let url = &db_info.url;

    if !Sqlite::database_exists(&url).await? {
        info!("Database creating: {}", &url);
        Sqlite::create_database(&url).await?;
        info!("Database created successfully!");
    }

    let db = SqlitePoolOptions::new()
        .max_connections(db_info.max_connections)
        .connect(&url)
        .await?;

    sqlx::migrate!().run(&db).await?;

    info!("Database initialized successfully!");

    Ok(db)
}
