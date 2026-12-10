//! 初始化引导用例：判定是否需要引导，以及把管理员密码和权限骨架写进库。

use sqlx::SqlitePool;
use tokio::task;

use crate::application::setup::{SetupError, SetupInput, SetupOutcome};
use crate::authentication::repository::{group_repository, user_repository};
use crate::authentication::service::password::hash_password;
use crate::domain::account;
use crate::domain::setup::{self, SetupStatus};
use crate::infrastructure::repository::settings_repository;

/// 初始化引导用例入口
#[derive(Debug, Clone)]
pub struct SetupService {
    db: SqlitePool,
}

impl SetupService {
    pub fn new(db: SqlitePool) -> Self {
        Self { db }
    }

    /// 前端要不要把用户拦到引导页
    pub async fn status(&self) -> Result<SetupStatus, SetupError> {
        let mut conn = self.db.acquire().await?;
        let mark = settings_repository::find_value(&mut conn, setup::SETUP_MARK_KEY).await?;
        let admins = group_repository::select_admin_accounts(&mut conn).await?;

        Ok(SetupStatus::new(mark.as_deref(), &admins))
    }

    /// 设置管理员密码。已经初始化过就直接拒绝 —— 这是个不设防的公开入口。
    pub async fn provision(&self, input: SetupInput) -> Result<SetupOutcome, SetupError> {
        {
            let mut conn = self.db.acquire().await?;
            let mark = settings_repository::find_value(&mut conn, setup::SETUP_MARK_KEY).await?;
            if mark.is_some() {
                return Err(SetupError::AlreadyConfigured);
            }
        }

        let username = account::normalize_username(&input.username)?;
        account::validate_password(&input.password)?;
        let hash = hash_in_background(input.password).await?;

        // 密码、分组、标记放一个事务：避免半路失败留下一个没权限的管理员
        let mut tx = self.db.begin().await?;

        group_repository::ensure_admin_scaffold(&mut *tx).await?;

        let (user_id, created) =
            match user_repository::select_id_by_username(&mut tx, &username).await? {
                Some(id) => {
                    // 复用同名账号，直接覆盖密码
                    user_repository::update_password(&mut tx, id, &hash).await?;
                    (id, false)
                }
                None => (
                    user_repository::insert_user(&mut tx, &username, &hash).await?,
                    true,
                ),
            };

        for group in [account::USER_GROUP, account::ADMIN_GROUP] {
            group_repository::attach_user_group(&mut tx, user_id, group).await?;
        }

        settings_repository::upsert_value(&mut tx, setup::SETUP_MARK_KEY, "1").await?;
        tx.commit().await?;

        // 事务提交后按 id 读回完整账号，交给 HTTP 层建立会话
        let mut conn = self.db.acquire().await?;
        let user = user_repository::select_user_by_id(&mut conn, user_id)
            .await?
            .ok_or_else(|| SetupError::Internal("管理员账号写入后读不回来".to_string()))?;

        Ok(SetupOutcome { user, created })
    }
}

/// argon2 是 CPU 密集型，丢到阻塞线程池，别占着 tokio 的 worker
async fn hash_in_background(password: String) -> Result<String, SetupError> {
    task::spawn_blocking(move || hash_password(&password))
        .await
        .map_err(|err| SetupError::Hashing(err.to_string()))?
        .map_err(SetupError::Hashing)
}
