//! 初始化引导用例。

mod error;
mod model;
mod service;

pub use error::SetupError;
pub use model::{SetupInput, SetupOutcome};
pub use service::SetupService;
