//! 初始化引导的失败原因。HTTP 层据此决定状态码，响应格式不在这里拼。

use crate::domain::account::RuleError;

#[derive(Debug, thiserror::Error)]
pub enum SetupError {
    /// 完成标记已经写过：公开接口不再接受改密码
    #[error("初始化已经完成，修改密码请登录后到 用户管理 操作")]
    AlreadyConfigured,

    /// 用户名 / 密码不满足领域规则
    #[error(transparent)]
    Rule(#[from] RuleError),

    /// 数据库读写失败
    #[error(transparent)]
    Storage(#[from] sqlx::Error),

    /// 密码哈希失败
    #[error("密码哈希失败：{0}")]
    Hashing(String),

    /// 事务提交后读不回来之类的内部不一致
    #[error("{0}")]
    Internal(String),
}
