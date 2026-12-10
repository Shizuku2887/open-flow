use std::collections::HashSet;

use axum_login::{AuthnBackend, AuthzBackend, UserId};
use sqlx::SqlitePool;
use tokio::task;

use super::repository::{
    user_repository::{select_user_by_username,select_user_by_user_id},
    permissions_repository::get_group_permissions_by_user_id
};
use super::model::{credentials::Credentials,user::User,permission::Permission};
use super::service::password::verify_password;

#[derive(Debug, Clone)]
pub struct Backend {
    db: SqlitePool,
}

impl Backend {
    pub fn new(db: SqlitePool) -> Self {
        Self { db }
    }
}

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error(transparent)]
    Sqlx(#[from] sqlx::Error),

    #[error(transparent)]
    TaskJoin(#[from] task::JoinError),

    #[error(transparent)]
    PasswordHash(#[from] argon2::password_hash::Error),
}

impl AuthnBackend for Backend {
    type User = User;
    type Credentials = Credentials;
    type Error = Error;

    async fn authenticate(
        &self,
        creds: Self::Credentials,
    ) -> Result<Option<Self::User>, Self::Error> {
        let user = select_user_by_username(&self.db , creds.username).await?;

        task::spawn_blocking(move || {
            match user {
                Some(user) => {
                    if verify_password(creds.password.as_bytes(), &user.password())? {
                        Ok(Some(user))
                    } else {
                        Ok(None)
                    }
                }
                None => Ok(None),                
            }

        })
        .await?
    }

    async fn get_user(&self, user_id: &UserId<Self>) -> Result<Option<Self::User>, Self::Error> {
        let user = select_user_by_user_id(&self.db , user_id).await?;
        Ok(user)
    }
}

impl AuthzBackend for Backend {
    type Permission = Permission;

    async fn get_group_permissions(
        &self,
        user: &Self::User,
    ) -> Result<HashSet<Self::Permission>, Self::Error> {
        let permissions = get_group_permissions_by_user_id(&self.db, user.id()).await?;

        Ok(permissions.into_iter().collect())
    }
}

pub type AuthSession = axum_login::AuthSession<Backend>;
