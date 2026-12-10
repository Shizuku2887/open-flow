//! 账号领域规则：用户名/密码约束，以及分组、权限的命名约定。
//!
//! 这些规则同时被「初始化引导」和「用户管理」使用，放在领域层保证两个入口
//! 的口径一致（也避免两边各写一份，改一处漏一处）。

/// 用户名长度下限 / 上限
pub const USERNAME_MIN_LEN: usize = 3;
pub const USERNAME_MAX_LEN: usize = 32;

/// 密码长度下限 / 上限。字符类型不做限制，纯数字也算合规。
pub const PASSWORD_MIN_LEN: usize = 6;
pub const PASSWORD_MAX_LEN: usize = 128;

/// 普通用户分组（拥有 protected.read）
pub const USER_GROUP: &str = "users";
/// 管理员分组（拥有 restricted.read）
pub const ADMIN_GROUP: &str = "superusers";
/// 管理员权限名
pub const ADMIN_PERMISSION: &str = "restricted.read";

/// 账号规则不满足的情况。文案直接面向用户，前端引导页用的是同一套措辞。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RuleError {
    UsernameLength,
    UsernameCharset,
    PasswordTooShort,
    PasswordTooLong,
}

impl std::fmt::Display for RuleError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            RuleError::UsernameLength => write!(
                f,
                "用户名长度需在 {USERNAME_MIN_LEN}-{USERNAME_MAX_LEN} 之间"
            ),
            RuleError::UsernameCharset => write!(f, "用户名只能包含字母、数字、_ - ."),
            RuleError::PasswordTooShort => write!(f, "密码至少 {PASSWORD_MIN_LEN} 位"),
            RuleError::PasswordTooLong => write!(f, "密码过长"),
        }
    }
}

impl std::error::Error for RuleError {}

/// 去掉首尾空白并校验用户名，返回可直接入库的账号名
pub fn normalize_username(raw: &str) -> Result<String, RuleError> {
    let name = raw.trim();
    let len = name.chars().count();
    if len < USERNAME_MIN_LEN || len > USERNAME_MAX_LEN {
        return Err(RuleError::UsernameLength);
    }
    if !name
        .chars()
        .all(|c| c.is_alphanumeric() || c == '_' || c == '-' || c == '.')
    {
        return Err(RuleError::UsernameCharset);
    }
    Ok(name.to_string())
}

/// 密码规则：只看长度
pub fn validate_password(password: &str) -> Result<(), RuleError> {
    let len = password.chars().count();
    if len < PASSWORD_MIN_LEN {
        return Err(RuleError::PasswordTooShort);
    }
    if len > PASSWORD_MAX_LEN {
        return Err(RuleError::PasswordTooLong);
    }
    Ok(())
}

/// 拥有管理员权限的账号。只需要 id / username，密码不往领域外带。
#[derive(Debug, Clone, PartialEq, Eq, sqlx::FromRow)]
pub struct AdminAccount {
    pub id: i64,
    pub username: String,
}
