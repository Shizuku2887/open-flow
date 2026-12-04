use serde::{Deserialize, Serialize};

#[derive(Debug, Deserialize,Serialize,sqlx::FromRow)]
pub struct User{
    id: u16,
    username: String,
    passwd: String,
    is_admin: bool
}