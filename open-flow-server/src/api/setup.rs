//! 初始化引导（首次启动设置管理员密码）。
//!
//! 只在「项目管理员还没配置密码」时开放：`app_settings` 里没有
//! `admin_password_set` 标记就算未配置。前端 open-flow-ui 的 `/setup`
//! 页面对应这里，它必须在任何人登录之前就能调通，所以不挂 require 层。
//!
//! 两个接口：
//! - `GET  /api/setup/status` 给前端判断要不要拦截到引导页；
//! - `POST /api/setup`        真正设置管理员密码（只能用一次）。

use std::time::{SystemTime, UNIX_EPOCH};

use axum::{
    Json, Router,
    extract::{State, rejection::JsonRejection},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use axum_login::AuthzBackend;
use serde::Deserialize;
use serde_json::json;
use sqlx::SqlitePool;

use crate::api::auth::model::login_response::LoginResponse;
use crate::api::response::AppResponse;
use crate::authentication::backend::AuthSession;
use crate::authentication::model::user::User;
use crate::authentication::service::password::hash_password;

/// 初始化完成标记的键名
const SETUP_MARK_KEY: &str = "admin_password_set";
/// 管理员分组（拥有 restricted.read）
const ADMIN_GROUP: &str = "superusers";
/// 普通用户分组（拥有 protected.read），管理员顺带挂上
const USER_GROUP: &str = "users";
/// 管理员权限名
const ADMIN_PERMISSION: &str = "restricted.read";

/// 管理员密码长度下限，前端引导页要展示同样的规则
const PASSWORD_MIN_LEN: usize = 6;
const PASSWORD_MAX_LEN: usize = 128;
/// 用户名长度约束，与用户管理接口保持一致
const USERNAME_MIN_LEN: usize = 3;
const USERNAME_MAX_LEN: usize = 32;

pub fn router(db: SqlitePool) -> Router<()> {
    Router::new()
        .route("/api/setup/status", get(setup_status))
        .route("/api/setup", post(setup))
        .with_state(db)
}

#[derive(Debug, Deserialize)]
struct SetupRequest {
    username: String,
    password: String,
}

fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}

/// 用户名规则，返回第一条不满足的原因
fn username_problem(username: &str) -> Option<String> {
    let len = username.chars().count();
    if len < USERNAME_MIN_LEN || len > USERNAME_MAX_LEN {
        return Some(format!(
            "用户名长度需在 {USERNAME_MIN_LEN}-{USERNAME_MAX_LEN} 之间"
        ));
    }
    if !username
        .chars()
        .all(|c| c.is_alphanumeric() || c == '_' || c == '-' || c == '.')
    {
        return Some("用户名只能包含字母、数字、_ - .".to_string());
    }
    None
}

/// 管理员密码规则：只要求长度，字符类型不做限制（纯数字也行）
fn password_problem(password: &str) -> Option<String> {
    let len = password.chars().count();
    if len < PASSWORD_MIN_LEN {
        return Some(format!("密码至少 {PASSWORD_MIN_LEN} 位"));
    }
    if len > PASSWORD_MAX_LEN {
        return Some("密码过长".to_string());
    }
    None
}

/// 读初始化标记；Some 表示已经配置过
async fn setup_mark(db: &SqlitePool) -> Result<Option<String>, sqlx::Error> {
    sqlx::query_scalar::<_, String>("select value from app_settings where key = ?")
        .bind(SETUP_MARK_KEY)
        .fetch_optional(db)
        .await
}

/// 现有管理员：(id, username, password)
async fn admin_accounts(db: &SqlitePool) -> Result<Vec<(i64, String, String)>, sqlx::Error> {
    sqlx::query_as::<_, (i64, String, String)>(
        "select distinct u.id, u.username, u.password from users u \
         join users_groups ug on ug.user_id = u.id \
         join groups_permissions gp on gp.group_id = ug.group_id \
         join permissions p on p.id = gp.permission_id \
         where p.name = ? order by u.id",
    )
    .bind(ADMIN_PERMISSION)
    .fetch_all(db)
    .await
}

fn internal(err: impl ToString) -> Response {
    AppResponse::<()>::internal_error(err.to_string()).into_response()
}

/// 前端要不要把用户拦到引导页
async fn setup_status(State(db): State<SqlitePool>) -> Response {
    let mark = match setup_mark(&db).await {
        Ok(mark) => mark,
        Err(err) => return internal(err),
    };
    let admins = match admin_accounts(&db).await {
        Ok(admins) => admins,
        Err(err) => return internal(err),
    };

    AppResponse::ok(json!({
        // 没写过标记 = 管理员密码还没配置过
        "needs_setup": mark.is_none(),
        // 已经有管理员账号时，引导页只改密码；没有则新建一个
        "admin_exists": !admins.is_empty(),
        "suggested_username": admins
            .first()
            .map(|(_, username, _)| username.clone())
            .unwrap_or_else(|| "admin".to_string()),
        "username_min_length": USERNAME_MIN_LEN,
        "username_max_length": USERNAME_MAX_LEN,
        "password_min_length": PASSWORD_MIN_LEN,
        "password_max_length": PASSWORD_MAX_LEN,
    }))
    .into_response()
}

/// 设置管理员密码。成功后直接建立会话，省掉一次登录输入。
async fn setup(
    State(db): State<SqlitePool>,
    auth_session: AuthSession,
    payload: Result<Json<SetupRequest>, JsonRejection>,
) -> Response {
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => {
            return AppResponse::<()>::bad_request(format!("参数解析失败：{err}")).into_response()
        }
    };

    // 已经初始化过就不接受，避免这个公开接口被拿去改密码
    match setup_mark(&db).await {
        Ok(None) => {}
        Ok(Some(_)) => {
            return AppResponse::<()>::conflict("初始化已经完成，修改密码请登录后到 用户管理 操作")
                .into_response();
        }
        Err(err) => return internal(err),
    }

    let username = req.username.trim().to_string();
    if let Some(msg) = username_problem(&username) {
        return AppResponse::<()>::bad_request(msg).into_response();
    }
    if let Some(msg) = password_problem(&req.password) {
        return AppResponse::<()>::bad_request(msg).into_response();
    }

    let hash = match hash_password(&req.password) {
        Ok(hash) => hash,
        Err(msg) => return internal(format!("密码哈希失败：{msg}")),
    };

    // 密码、分组、标记放在一个事务里，避免半路失败留下没权限的管理员
    let mut tx = match db.begin().await {
        Ok(tx) => tx,
        Err(err) => return internal(err),
    };

    let existing: Result<Option<i64>, sqlx::Error> =
        sqlx::query_scalar("select id from users where username = ?")
            .bind(&username)
            .fetch_optional(&mut *tx)
            .await;

    let user_id = match existing {
        Ok(Some(id)) => {
            // 复用同名账号，直接覆盖密码
            if let Err(err) = sqlx::query("update users set password = ? where id = ?")
                .bind(&hash)
                .bind(id)
                .execute(&mut *tx)
                .await
            {
                return internal(err);
            }
            id
        }
        Ok(None) => {
            let insert = sqlx::query("insert into users (username, password) values (?, ?)")
                .bind(&username)
                .bind(&hash)
                .execute(&mut *tx)
                .await;
            match insert {
                Ok(res) => res.last_insert_rowid(),
                Err(err) => return internal(err),
            }
        }
        Err(err) => return internal(err),
    };

    if let Err(err) = attach_groups(&mut tx, user_id).await {
        return internal(err);
    }

    let mark = sqlx::query(
        "insert into app_settings (key, value, updated_at) values (?, ?, ?) \
         on conflict(key) do update set value = excluded.value, updated_at = excluded.updated_at",
    )
    .bind(SETUP_MARK_KEY)
    .bind("1")
    .bind(now_secs())
    .execute(&mut *tx)
    .await;
    if let Err(err) = mark {
        return internal(err);
    }

    if let Err(err) = tx.commit().await {
        return internal(err);
    }

    // 直接把管理员登进去
    let user: Result<Option<User>, sqlx::Error> =
        sqlx::query_as("select id, username, password from users where id = ?")
            .bind(user_id)
            .fetch_optional(&db)
            .await;
    let user = match user {
        Ok(Some(user)) => user,
        Ok(None) => return internal("管理员账号写入后读不回来"),
        Err(err) => return internal(err),
    };

    if let Err(err) = auth_session.login(&user).await {
        tracing::error!("初始化后建立会话失败: {err:?}");
        // 密码已经写好了，这里只是没能自动登录，让前端去登录页
        return AppResponse::bad_request("管理员密码已设置，请用新密码登录").into_response();
    }

    let backend = auth_session.backend();
    match backend.get_group_permissions(&user).await {
        Ok(permission) => {
            let res = LoginResponse::new(*user.id(), user.username.clone(), permission);
            AppResponse::ok(res).into_response()
        }
        Err(err) => AppResponse::bad_request(format!(
            "管理员密码已设置，但读取权限失败：{err}"
        ))
        .into_response(),
    }
}

/// 确保 superusers / users 分组和 restricted.read 权限都存在，并把账号挂上去
async fn attach_groups(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: i64,
) -> Result<(), sqlx::Error> {
    for group in [USER_GROUP, ADMIN_GROUP] {
        sqlx::query("insert into groups (name) select ? where not exists (select 1 from groups where name = ?)")
            .bind(group)
            .bind(group)
            .execute(&mut **tx)
            .await?;
    }
    sqlx::query(
        "insert into permissions (name) select ? where not exists (select 1 from permissions where name = ?)",
    )
    .bind(ADMIN_PERMISSION)
    .bind(ADMIN_PERMISSION)
    .execute(&mut **tx)
    .await?;

    sqlx::query(
        "insert into groups_permissions (group_id, permission_id) \
         select g.id, p.id from groups g, permissions p \
         where g.name = ? and p.name = ? \
           and not exists (select 1 from groups_permissions gp where gp.group_id = g.id and gp.permission_id = p.id)",
    )
    .bind(ADMIN_GROUP)
    .bind(ADMIN_PERMISSION)
    .execute(&mut **tx)
    .await?;

    for group in [USER_GROUP, ADMIN_GROUP] {
        sqlx::query(
            "insert into users_groups (user_id, group_id) \
             select ?, g.id from groups g where g.name = ? \
               and not exists (select 1 from users_groups ug where ug.user_id = ? and ug.group_id = g.id)",
        )
        .bind(user_id)
        .bind(group)
        .bind(user_id)
        .execute(&mut **tx)
        .await?;
    }

    Ok(())
}
