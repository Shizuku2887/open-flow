use sqlx::{Pool, Sqlite, Error};

use super::super::model::permission::Permission;

pub async fn get_group_permissions_by_user_id(db: &Pool<Sqlite>,user_id: &i64) -> Result<Vec<Permission>,Error>{
    let permissions: Vec<Permission> = sqlx::query_as(
        r#"
        select distinct permissions.name
        from users
        join users_groups on users.id = users_groups.user_id
        join groups_permissions on users_groups.group_id = groups_permissions.group_id
        join permissions on groups_permissions.permission_id = permissions.id
        where users.id = ?
        "#,
    )
    .bind(user_id)
    .fetch_all(db)
    .await?;

    Ok(permissions)
}