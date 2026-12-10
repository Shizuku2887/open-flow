use sqlx::{Error, Pool, Sqlite, SqliteConnection};

use super::super::model::user::User;

pub async fn select_user_by_username(db: &Pool<Sqlite>, username: String) -> Result<Option<User>,Error> {
    let user: Option<User> = sqlx::query_as("select * from users where username = ? ")
        .bind(username)
        .fetch_optional(db)
        .await?;

    Ok(user)
}

pub async fn select_user_by_user_id(db: &Pool<Sqlite>, user_id: &i64) -> Result<Option<User>,Error> {
    let user = sqlx::query_as("select * from users where id = ?")
        .bind(user_id)
        .fetch_optional(db)
        .await?;

    Ok(user)
}

/// 按用户名查 id。「同名账号就改密码」这类语义只需要 id，不必把哈希读出来。
pub async fn select_id_by_username(
    conn: &mut SqliteConnection,
    username: &str,
) -> Result<Option<i64>, Error> {
    sqlx::query_scalar("select id from users where username = ?")
        .bind(username)
        .fetch_optional(&mut *conn)
        .await
}

/// 覆盖指定账号的密码哈希
pub async fn update_password(
    conn: &mut SqliteConnection,
    user_id: i64,
    hash: &str,
) -> Result<(), Error> {
    sqlx::query("update users set password = ? where id = ?")
        .bind(hash)
        .bind(user_id)
        .execute(&mut *conn)
        .await?;

    Ok(())
}

/// 新建账号，返回自增 id
pub async fn insert_user(
    conn: &mut SqliteConnection,
    username: &str,
    hash: &str,
) -> Result<i64, Error> {
    let res = sqlx::query("insert into users (username, password) values (?, ?)")
        .bind(username)
        .bind(hash)
        .execute(&mut *conn)
        .await?;

    Ok(res.last_insert_rowid())
}

/// 按 id 读回账号（建立会话要用，带密码哈希）
pub async fn select_user_by_id(
    conn: &mut SqliteConnection,
    user_id: i64,
) -> Result<Option<User>, Error> {
    sqlx::query_as("select * from users where id = ?")
        .bind(user_id)
        .fetch_optional(&mut *conn)
        .await
}
