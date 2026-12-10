//! 分组 / 权限的持久化：管理员账号查询，以及初始化引导要铺的权限骨架。

use sqlx::{Error, SqliteConnection};

use crate::domain::account::{self, AdminAccount};

/// 列出拥有管理员权限的账号，按 id 排序
pub async fn select_admin_accounts(
    conn: &mut SqliteConnection,
) -> Result<Vec<AdminAccount>, Error> {
    sqlx::query_as::<_, AdminAccount>(
        "select distinct u.id, u.username from users u \
         join users_groups ug on ug.user_id = u.id \
         join groups_permissions gp on gp.group_id = ug.group_id \
         join permissions p on p.id = gp.permission_id \
         where p.name = ? order by u.id",
    )
    .bind(account::ADMIN_PERMISSION)
    .fetch_all(&mut *conn)
    .await
}

/// 确保 users / superusers 分组、restricted.read 权限及分组权限都存在
pub async fn ensure_admin_scaffold(conn: &mut SqliteConnection) -> Result<(), Error> {
    for group in [account::USER_GROUP, account::ADMIN_GROUP] {
        sqlx::query(
            "insert into groups (name) select ? where not exists (select 1 from groups where name = ?)",
        )
        .bind(group)
        .bind(group)
        .execute(&mut *conn)
        .await?;
    }

    sqlx::query(
        "insert into permissions (name) select ? where not exists (select 1 from permissions where name = ?)",
    )
    .bind(account::ADMIN_PERMISSION)
    .bind(account::ADMIN_PERMISSION)
    .execute(&mut *conn)
    .await?;

    sqlx::query(
        "insert into groups_permissions (group_id, permission_id) \
         select g.id, p.id from groups g, permissions p \
         where g.name = ? and p.name = ? \
           and not exists (select 1 from groups_permissions gp where gp.group_id = g.id and gp.permission_id = p.id)",
    )
    .bind(account::ADMIN_GROUP)
    .bind(account::ADMIN_PERMISSION)
    .execute(&mut *conn)
    .await?;

    Ok(())
}

/// 把账号挂到分组上（已经挂过就跳过）
pub async fn attach_user_group(
    conn: &mut SqliteConnection,
    user_id: i64,
    group: &str,
) -> Result<(), Error> {
    sqlx::query(
        "insert into users_groups (user_id, group_id) \
         select ?, g.id from groups g where g.name = ? \
           and not exists (select 1 from users_groups ug where ug.user_id = ? and ug.group_id = g.id)",
    )
    .bind(user_id)
    .bind(group)
    .bind(user_id)
    .execute(&mut *conn)
    .await?;

    Ok(())
}
