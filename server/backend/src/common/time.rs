//! 时间工具：库里存的是 unix 秒（f64），前端按秒做「xx 秒前」这类相对时间。

use std::time::{SystemTime, UNIX_EPOCH};

/// 当前 unix 时间戳（秒，带小数）
pub fn now_secs() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}
