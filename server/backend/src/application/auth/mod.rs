//! 登录相关用例。

mod error;
mod model;
mod service;

pub use error::AuthError;
pub use model::AuthenticatedUser;
pub use service::AuthService;
