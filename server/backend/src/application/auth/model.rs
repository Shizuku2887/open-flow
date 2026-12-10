//! 登录相关用例的入参 / 出参。

use std::collections::HashSet;

use crate::authentication::model::permission::Permission;
use crate::authentication::model::user::User;

/// 凭据校验通过的账号，以及它当前的权限集合
#[derive(Debug)]
pub struct AuthenticatedUser {
    pub user: User,
    pub permissions: HashSet<Permission>,
}
