//! 初始化引导（首次启动设置管理员密码）的领域模型。

use crate::domain::account::AdminAccount;

/// 初始化完成标记：`app_settings` 里存在这个键 = 管理员密码已经配置过
pub const SETUP_MARK_KEY: &str = "admin_password_set";

/// 库里还没有管理员时，引导页建议使用的账号名
pub const DEFAULT_ADMIN_USERNAME: &str = "admin";

/// 引导页判定所需的初始化状态
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SetupStatus {
    /// 还没写过完成标记 -> 需要引导
    pub needs_setup: bool,
    /// 库里已有管理员账号 -> 引导只改密码，不新建账号
    pub admin_exists: bool,
    /// 建议填入的用户名
    pub suggested_username: String,
}

impl SetupStatus {
    /// 由完成标记与现有管理员列表推导状态
    pub fn new(mark: Option<&str>, admins: &[AdminAccount]) -> Self {
        Self {
            needs_setup: mark.is_none(),
            admin_exists: !admins.is_empty(),
            suggested_username: admins
                .first()
                .map(|admin| admin.username.clone())
                .unwrap_or_else(|| DEFAULT_ADMIN_USERNAME.to_string()),
        }
    }
}
