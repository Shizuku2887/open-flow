use std::collections::HashSet;
use serde::Serialize;

use crate::authentication::model::permission::Permission;

#[derive(Debug, Clone, Serialize)]
pub struct LoginResponse{
    user: User,
    permission: HashSet<Permission>
}

impl LoginResponse {
    pub fn new(id: i64, username: String, permission: HashSet<Permission>) -> Self {
        Self { user: User::new(id, username), permission: permission }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct User{
    id: i64,
    username: String
}

impl User {
    pub fn new(id: i64,username: String) -> Self {
        Self { id, username }
    }
}

