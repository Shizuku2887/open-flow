//! 登录相关的 HTTP 数据结构。字段名就是给前端的，别随手改。

use std::collections::HashSet;

use serde::Serialize;

use crate::authentication::model::permission::Permission;

/// 登录 / 引导初始化 / 取当前用户，三处回包同构
#[derive(Debug, Clone, Serialize)]
pub struct LoginResponse {
    user: LoginUser,
    permission: HashSet<Permission>,
}

impl LoginResponse {
    pub fn new(id: i64, username: String, permission: HashSet<Permission>) -> Self {
        Self {
            user: LoginUser::new(id, username),
            permission,
        }
    }
}

/// 回包里的账号：只暴露 id 和用户名，别把密码哈希带出去
#[derive(Debug, Clone, Serialize)]
pub struct LoginUser {
    id: i64,
    username: String,
}

impl LoginUser {
    pub fn new(id: i64, username: String) -> Self {
        Self { id, username }
    }
}
