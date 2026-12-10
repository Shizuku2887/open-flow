//! 登录用例：校验凭据、取权限，交给 HTTP 层去建会话。

use std::collections::HashSet;

use axum_login::{AuthnBackend, AuthzBackend};

use crate::application::auth::{AuthError, AuthenticatedUser};
use crate::authentication::backend::Backend;
use crate::authentication::model::credentials::Credentials;
use crate::authentication::model::permission::Permission;
use crate::authentication::model::user::User;

/// 登录相关的用例入口。会话 cookie 不在这里管，HTTP 层负责。
#[derive(Debug, Clone)]
pub struct AuthService {
    backend: Backend,
}

impl AuthService {
    pub fn new(backend: Backend) -> Self {
        Self { backend }
    }

    /// 用户名 + 密码换账号与权限
    pub async fn sign_in(&self, credentials: Credentials) -> Result<AuthenticatedUser, AuthError> {
        let user = self
            .backend
            .authenticate(credentials)
            .await?
            .ok_or(AuthError::InvalidCredentials)?;

        let permissions = self.permissions_of(&user).await?;

        Ok(AuthenticatedUser { user, permissions })
    }

    /// 已登录账号的权限：每次现查，分组被改过时前端刷新也能拿到最新值
    pub async fn permissions_of(&self, user: &User) -> Result<HashSet<Permission>, AuthError> {
        Ok(self.backend.get_group_permissions(user).await?)
    }
}
