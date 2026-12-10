use sqlx::{Error, Pool, Sqlite};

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
