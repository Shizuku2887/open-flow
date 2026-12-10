use serde::Serialize;
use sqlx::prelude::FromRow;

#[derive(Debug, Clone, Eq, PartialEq, Hash, FromRow, Serialize)]
pub struct Permission {
    pub name: String,
}

impl From<&str> for Permission {
    fn from(name: &str) -> Self {
        Permission {
            name: name.to_string(),
        }
    }
}