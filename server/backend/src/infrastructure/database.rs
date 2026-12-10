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

    if let Err(err) = sqlx::migrate!().run(&db).await {
        tracing::error!("数据库迁移失败：{err}");
        tracing::error!(
            "如果是旧版本的开发库（迁移文件改过、校验和对不上），删掉 data/biliflow.db（含 -wal/-shm）后重启即可，\
             重新初始化后会自动进入管理员初始化引导 /setup"
        );
        return Err(err.into());
    }

    info!("Database initialized successfully!");

    Ok(db)
}
