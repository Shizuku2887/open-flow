//! `app_settings` 键值表的持久化。目前只服务初始化引导的完成标记。

use sqlx::{Error, SqliteConnection};

use crate::common::time::now_secs;

/// 读一个设置项；`None` = 从来没写过
pub async fn find_value(conn: &mut SqliteConnection, key: &str) -> Result<Option<String>, Error> {
    sqlx::query_scalar::<_, String>("select value from app_settings where key = ?")
        .bind(key)
        .fetch_optional(&mut *conn)
        .await
}

/// 写入或覆盖一个设置项
pub async fn upsert_value(
    conn: &mut SqliteConnection,
    key: &str,
    value: &str,
) -> Result<(), Error> {
    sqlx::query(
        "insert into app_settings (key, value, updated_at) values (?, ?, ?) \
         on conflict(key) do update set value = excluded.value, updated_at = excluded.updated_at",
    )
    .bind(key)
    .bind(value)
    .bind(now_secs())
    .execute(&mut *conn)
    .await?;

    Ok(())
}
