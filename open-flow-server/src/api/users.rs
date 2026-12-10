use axum::{
    Json, Router,
    extract::{Path, State},
    response::{IntoResponse, Response},
    routing::{get, patch},
};
use serde::Deserialize;
use serde_json::json;
use sqlx::SqlitePool;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::api::flow::handler::{is_admin, FlowCtx};
use crate::api::response::AppResponse;
use crate::authentication::backend::AuthSession;
use crate::authentication::service::password::hash_password;

/// 用户管理：全部接口都要求管理员（restricted.read）
pub fn router(db: SqlitePool) -> Router<()> {
    Router::new()
        .route("/api/users", get(list_users).post(create_user))
        .route("/api/users/{id}", patch(update_user).delete(delete_user))
        .route("/api/groups", get(list_groups))
        .with_state(db)
}

#[derive(Debug, Deserialize)]
struct CreateUserRequest {
    username: String,
    password: String,
    #[serde(default)]
    groups: Vec<String>,
}

#[derive(Debug, Deserialize)]
struct UpdateUserRequest {
    #[serde(default)]
    username: Option<String>,
    #[serde(default)]
    password: Option<String>,
    #[serde(default)]
    groups: Option<Vec<String>>,
}

fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}

fn normalize_username(raw: &str) -> Result<String, String> {
    let name = raw.trim();
    if name.chars().count() < 3 || name.chars().count() > 32 {
        return Err("用户名长度需在 3-32 之间".into());
    }
    if !name
        .chars()
        .all(|c| c.is_alphanumeric() || c == '_' || c == '-' || c == '.')
    {
        return Err("用户名只能包含字母、数字、_ - .".into());
    }
    Ok(name.to_string())
}

fn validate_password(password: &str) -> Result<(), String> {
    if password.chars().count() < 6 {
        return Err("密码至少 6 位".into());
    }
    if password.chars().count() > 128 {
        return Err("密码过长".into());
    }
    Ok(())
}

async fn require_admin(db: &SqlitePool, session: &AuthSession) -> Result<i64, Response> {
    let Some(user) = session.user().await else {
        return Err(AppResponse::<()>::unauthorized("需要后台登录").into_response());
    };
    let me = *user.id();
    let ctx = FlowCtx {
        db: db.clone(),
        register_secret: None,
    };
    if !is_admin(&ctx, me).await {
        return Err(AppResponse::<()>::forbidden("只有管理员可以管理用户").into_response());
    }
    Ok(me)
}

async fn permissions_of(db: &SqlitePool, user_id: i64) -> Vec<String> {
    sqlx::query_scalar::<_, String>(
        "select distinct p.name from users \
         join users_groups ug on ug.user_id = users.id \
         join groups_permissions gp on gp.group_id = ug.group_id \
         join permissions p on p.id = gp.permission_id \
         where users.id = ?",
    )
    .bind(user_id)
    .fetch_all(db)
    .await
    .unwrap_or_default()
}

async fn groups_of(db: &SqlitePool, user_id: i64) -> Vec<String> {
    sqlx::query_scalar::<_, String>(
        "select g.name from users_groups ug join groups g on g.id = ug.group_id \
         where ug.user_id = ? order by g.name",
    )
    .bind(user_id)
    .fetch_all(db)
    .await
    .unwrap_or_default()
}

async fn missing_group(db: &SqlitePool, names: &[String]) -> Result<Option<String>, sqlx::Error> {
    for name in names {
        let found: Option<i64> = sqlx::query_scalar("select id from groups where name = ?")
            .bind(name)
            .fetch_optional(db)
            .await?;
        if found.is_none() {
            return Ok(Some(name.clone()));
        }
    }
    Ok(None)
}

async fn set_groups(db: &SqlitePool, user_id: i64, names: &[String]) -> Result<(), sqlx::Error> {
    sqlx::query("delete from users_groups where user_id = ?")
        .bind(user_id)
        .execute(db)
        .await?;
    for name in names {
        sqlx::query(
            "insert into users_groups (user_id, group_id) \
             select ?, id from groups where name = ?",
        )
        .bind(user_id)
        .bind(name)
        .execute(db)
        .await?;
    }
    Ok(())
}

/// 除 exclude 之外还有几个管理员
async fn admin_count(db: &SqlitePool, exclude: Option<i64>) -> Result<i64, sqlx::Error> {
    sqlx::query_scalar(
        "select count(distinct u.id) from users u \
         join users_groups ug on ug.user_id = u.id \
         join groups_permissions gp on gp.group_id = ug.group_id \
         join permissions p on p.id = gp.permission_id \
         where p.name = 'restricted.read' and (? is null or u.id <> ?)",
    )
    .bind(exclude)
    .bind(exclude)
    .fetch_one(db)
    .await
}

async fn user_payload(db: &SqlitePool, user_id: i64) -> serde_json::Value {
    let groups = groups_of(db, user_id).await;
    let permissions = permissions_of(db, user_id).await;
    json!({
        "id": user_id,
        "groups": groups,
        "permissions": permissions,
        "is_admin": permissions.iter().any(|p| p == "restricted.read"),
    })
}

async fn list_users(State(db): State<SqlitePool>, session: AuthSession) -> Response {
    if let Err(resp) = require_admin(&db, &session).await {
        return resp;
    }

    let rows: Result<Vec<(i64, String, i64, Option<String>, Option<String>)>, sqlx::Error> =
        sqlx::query_as(
            "select u.id, u.username, \
               (select count(*) from flow_devices d where d.user_id = u.id) as device_count, \
               (select group_concat(p.name, ',') from users_groups ug \
                  join groups_permissions gp on gp.group_id = ug.group_id \
                  join permissions p on p.id = gp.permission_id \
                  where ug.user_id = u.id) as perms, \
               (select group_concat(g.name, ',') from users_groups ug \
                  join groups g on g.id = ug.group_id \
                  where ug.user_id = u.id) as groups \
             from users u order by u.id",
        )
        .fetch_all(&db)
        .await;

    match rows {
        Ok(rows) => {
            let users: Vec<serde_json::Value> = rows
                .into_iter()
                .map(|(id, username, device_count, perms, groups)| {
                    let permissions: Vec<String> = perms
                        .unwrap_or_default()
                        .split(',')
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string())
                        .collect();
                    let group_list: Vec<String> = groups
                        .unwrap_or_default()
                        .split(',')
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string())
                        .collect();
                    let admin = permissions.iter().any(|p| p == "restricted.read");
                    json!({
                        "id": id,
                        "username": username,
                        "device_count": device_count,
                        "permissions": permissions,
                        "groups": group_list,
                        "is_admin": admin,
                    })
                })
                .collect();
            AppResponse::ok(json!({ "users": users, "server_time": now_secs() })).into_response()
        }
        Err(err) => AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }
}

async fn list_groups(State(db): State<SqlitePool>, session: AuthSession) -> Response {
    if let Err(resp) = require_admin(&db, &session).await {
        return resp;
    }

    let rows: Result<Vec<(String, Option<String>)>, sqlx::Error> = sqlx::query_as(
        "select g.name, \
           (select group_concat(p.name, ',') from groups_permissions gp \
              join permissions p on p.id = gp.permission_id where gp.group_id = g.id) \
         from groups g order by g.id",
    )
    .fetch_all(&db)
    .await;

    match rows {
        Ok(rows) => {
            let groups: Vec<serde_json::Value> = rows
                .into_iter()
                .map(|(name, perms)| {
                    let permissions: Vec<String> = perms
                        .unwrap_or_default()
                        .split(',')
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string())
                        .collect();
                    json!({ "name": name, "permissions": permissions })
                })
                .collect();
            AppResponse::ok(json!({ "groups": groups })).into_response()
        }
        Err(err) => AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }
}

async fn create_user(
    State(db): State<SqlitePool>,
    session: AuthSession,
    payload: Result<Json<CreateUserRequest>, axum::extract::rejection::JsonRejection>,
) -> Response {
    if let Err(resp) = require_admin(&db, &session).await {
        return resp;
    }
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };

    let username = match normalize_username(&req.username) {
        Ok(name) => name,
        Err(msg) => return AppResponse::<()>::bad_request(msg).into_response(),
    };
    if let Err(msg) = validate_password(&req.password) {
        return AppResponse::<()>::bad_request(msg).into_response();
    }
    match missing_group(&db, &req.groups).await {
        Ok(Some(name)) => {
            return AppResponse::<()>::bad_request(format!("分组不存在：{name}")).into_response()
        }
        Ok(None) => {}
        Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }

    let exists: Result<Option<i64>, sqlx::Error> =
        sqlx::query_scalar("select id from users where username = ?")
            .bind(&username)
            .fetch_optional(&db)
            .await;
    match exists {
        Ok(Some(_)) => return AppResponse::<()>::bad_request("用户名已存在").into_response(),
        Ok(None) => {}
        Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }

    let hash = match hash_password(&req.password) {
        Ok(hash) => hash,
        Err(msg) => return AppResponse::<()>::internal_error(format!("密码哈希失败：{msg}")).into_response(),
    };

    let insert = sqlx::query("insert into users (username, password) values (?, ?)")
        .bind(&username)
        .bind(hash)
        .execute(&db)
        .await;
    let user_id = match insert {
        Ok(res) => res.last_insert_rowid(),
        Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
    };

    if let Err(err) = set_groups(&db, user_id, &req.groups).await {
        return AppResponse::<()>::internal_error(err.to_string()).into_response();
    }

    AppResponse::ok(json!({ "user": user_payload(&db, user_id).await })).into_response()
}

async fn update_user(
    State(db): State<SqlitePool>,
    session: AuthSession,
    Path(id): Path<i64>,
    payload: Result<Json<UpdateUserRequest>, axum::extract::rejection::JsonRejection>,
) -> Response {
    if let Err(resp) = require_admin(&db, &session).await {
        return resp;
    }
    let Json(req) = match payload {
        Ok(json) => json,
        Err(err) => return AppResponse::<()>::bad_request(format!("bad json: {err}")).into_response(),
    };

    let exists: Result<Option<i64>, sqlx::Error> = sqlx::query_scalar("select id from users where id = ?")
        .bind(id)
        .fetch_optional(&db)
        .await;
    match exists {
        Ok(Some(_)) => {}
        Ok(None) => return AppResponse::<()>::not_found("用户不存在").into_response(),
        Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }

    if let Some(username) = req.username.as_deref() {
        let normalized = match normalize_username(username) {
            Ok(name) => name,
            Err(msg) => return AppResponse::<()>::bad_request(msg).into_response(),
        };
        if let Err(err) = sqlx::query("update users set username = ? where id = ?")
            .bind(&normalized)
            .bind(id)
            .execute(&db)
            .await
        {
            return AppResponse::<()>::bad_request(format!("改用户名失败：{err}")).into_response();
        }
    }

    if let Some(password) = req.password.as_deref() {
        if let Err(msg) = validate_password(password) {
            return AppResponse::<()>::bad_request(msg).into_response();
        }
        let hash = match hash_password(password) {
            Ok(hash) => hash,
            Err(msg) => return AppResponse::<()>::internal_error(format!("密码哈希失败：{msg}")).into_response(),
        };
        if let Err(err) = sqlx::query("update users set password = ? where id = ?")
            .bind(hash)
            .bind(id)
            .execute(&db)
            .await
        {
            return AppResponse::<()>::internal_error(err.to_string()).into_response();
        }
    }

    if let Some(groups) = req.groups.as_ref() {
        match missing_group(&db, groups).await {
            Ok(Some(name)) => {
                return AppResponse::<()>::bad_request(format!("分组不存在：{name}")).into_response()
            }
            Ok(None) => {}
            Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
        }

        // 不允许把最后一个管理员降级
        let is_admin_now = permissions_of(&db, id)
            .await
            .iter()
            .any(|p| p == "restricted.read");
        let keeps_admin = groups.iter().any(|g| g == "superusers");
        if is_admin_now && !keeps_admin {
            match admin_count(&db, Some(id)).await {
                Ok(0) => {
                    return AppResponse::<()>::bad_request("至少要保留一个管理员").into_response()
                }
                Ok(_) => {}
                Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
            }
        }

        if let Err(err) = set_groups(&db, id, groups).await {
            return AppResponse::<()>::internal_error(err.to_string()).into_response();
        }
    }

    AppResponse::ok(json!({ "user": user_payload(&db, id).await })).into_response()
}

async fn delete_user(
    State(db): State<SqlitePool>,
    session: AuthSession,
    Path(id): Path<i64>,
) -> Response {
    let me = match require_admin(&db, &session).await {
        Ok(me) => me,
        Err(resp) => return resp,
    };
    if id == me {
        return AppResponse::<()>::bad_request("不能删除当前登录的账号").into_response();
    }

    let exists: Result<Option<i64>, sqlx::Error> = sqlx::query_scalar("select id from users where id = ?")
        .bind(id)
        .fetch_optional(&db)
        .await;
    match exists {
        Ok(Some(_)) => {}
        Ok(None) => return AppResponse::<()>::not_found("用户不存在").into_response(),
        Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
    }

    let is_admin_now = permissions_of(&db, id)
        .await
        .iter()
        .any(|p| p == "restricted.read");
    if is_admin_now {
        match admin_count(&db, Some(id)).await {
            Ok(0) => return AppResponse::<()>::bad_request("至少要保留一个管理员").into_response(),
            Ok(_) => {}
            Err(err) => return AppResponse::<()>::internal_error(err.to_string()).into_response(),
        }
    }

    if let Err(err) = sqlx::query("delete from users_groups where user_id = ?")
        .bind(id)
        .execute(&db)
        .await
    {
        return AppResponse::<()>::internal_error(err.to_string()).into_response();
    }
    // 设备归属置空，设备本身保留（可再被匹配码绑定）
    if let Err(err) = sqlx::query("update flow_devices set user_id = null where user_id = ?")
        .bind(id)
        .execute(&db)
        .await
    {
        return AppResponse::<()>::internal_error(err.to_string()).into_response();
    }
    // 配对码是短时效的一次性记录，user_id 又是 not null，直接删掉而不是置空
    if let Err(err) = sqlx::query("delete from flow_pairings where user_id = ?")
        .bind(id)
        .execute(&db)
        .await
    {
        return AppResponse::<()>::internal_error(err.to_string()).into_response();
    }
    if let Err(err) = sqlx::query("delete from users where id = ?")
        .bind(id)
        .execute(&db)
        .await
    {
        return AppResponse::<()>::internal_error(err.to_string()).into_response();
    }

    AppResponse::ok(json!({ "deleted": true, "id": id })).into_response()
}