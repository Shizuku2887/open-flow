//! 初始化引导的 HTTP 数据结构。字段名就是给前端的（snake_case），别随手改。

use serde::{Deserialize, Serialize};

use crate::domain::account;
use crate::domain::setup::SetupStatus;

#[derive(Debug, Deserialize)]
pub struct SetupRequest {
    pub username: String,
    pub password: String,
}

/// `GET /api/setup/status` 的响应体
#[derive(Debug, Serialize)]
pub struct SetupStatusResponse {
    pub needs_setup: bool,
    pub admin_exists: bool,
    pub suggested_username: String,
    pub username_min_length: usize,
    pub username_max_length: usize,
    pub password_min_length: usize,
    pub password_max_length: usize,
}

impl From<SetupStatus> for SetupStatusResponse {
    fn from(status: SetupStatus) -> Self {
        Self {
            needs_setup: status.needs_setup,
            admin_exists: status.admin_exists,
            suggested_username: status.suggested_username,
            username_min_length: account::USERNAME_MIN_LEN,
            username_max_length: account::USERNAME_MAX_LEN,
            password_min_length: account::PASSWORD_MIN_LEN,
            password_max_length: account::PASSWORD_MAX_LEN,
        }
    }
}
