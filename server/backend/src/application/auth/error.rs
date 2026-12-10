//! 登录用例的失败原因。HTTP 层据此决定状态码，响应格式不在这里拼。

use crate::authentication::backend;

#[derive(Debug, thiserror::Error)]
pub enum AuthError {
    /// 用户名不存在，或密码不对
    #[error("用户名或密码不正确")]
    InvalidCredentials,

    /// 数据库 / 密码哈希 / 阻塞任务等底层失败
    #[error(transparent)]
    Backend(#[from] backend::Error),
}
