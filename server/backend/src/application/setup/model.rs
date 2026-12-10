//! 初始化引导的用例入参 / 出参。

use crate::authentication::model::user::User;

/// 提交上来的初始化请求（用户名还没规范化）
#[derive(Debug, Clone)]
pub struct SetupInput {
    pub username: String,
    pub password: String,
}

/// 初始化成功的结果
#[derive(Debug)]
pub struct SetupOutcome {
    /// 建好或改好密码的管理员账号
    pub user: User,
    /// true = 新建了账号；false = 沿用了已有同名账号
    pub created: bool,
}
