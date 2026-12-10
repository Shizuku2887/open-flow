//! 后台页面用的实时推送通道。
//!
//! 语义只有一个「什么变了」：设备状态 / 匹配码 / 接管请求被改动时，服务端往
//! `/api/flow/ws` 推 `{"type":"change","topic":"devices"}`，页面收到后自己按需
//! 重拉对应的 REST 接口 —— 这样权限过滤、数据裁剪都还是原来那一套，不用在推送里
//! 再复制一遍。
//!
//! 另外每 20 秒发一次 ping：匹配码过期、接管请求过期这类「没有写操作」的变化，
//! 靠这一下让页面自己跟上来。

use std::time::Duration;

use axum::{
    extract::ws::{Message, WebSocket, WebSocketUpgrade},
    http::StatusCode,
    response::{IntoResponse, Response},
};
use serde_json::{Value, json};
use tokio::sync::broadcast;

use crate::authentication::backend::AuthSession;

use super::handler::live_hub;

/// 心跳间隔：页面在 20~40 秒内一定会重新对一次表
const PING_INTERVAL: Duration = Duration::from_secs(20);

/// GET /api/flow/ws
pub async fn ws(upgrade: WebSocketUpgrade, session: AuthSession) -> Response {
    // 后台页面才需要推送；没登录就别占着连接
    if session.user().await.is_none() {
        return StatusCode::UNAUTHORIZED.into_response();
    }

    upgrade.on_upgrade(handle).into_response()
}

async fn handle(mut socket: WebSocket) {
    let mut events = live_hub().subscribe();
    let mut ping = tokio::time::interval(PING_INTERVAL);

    if send(&mut socket, json!({ "type": "hello" })).await.is_err() {
        return;
    }

    loop {
        tokio::select! {
            _ = ping.tick() => {
                if send(&mut socket, json!({ "type": "ping" })).await.is_err() {
                    break;
                }
            }
            event = events.recv() => match event {
                Ok(topic) => {
                    if send(&mut socket, json!({ "type": "change", "topic": topic }))
                        .await
                        .is_err()
                    {
                        break;
                    }
                }
                // 客户端落后太多（连接卡了）：让它整体重拉一次，别去追积压的消息
                Err(broadcast::error::RecvError::Lagged(_)) => {
                    if send(&mut socket, json!({ "type": "change", "topic": "all" }))
                        .await
                        .is_err()
                    {
                        break;
                    }
                }
                Err(broadcast::error::RecvError::Closed) => break,
            },
            incoming = socket.recv() => match incoming {
                // 客户端不需要说话；断开或出错就收工
                None | Some(Ok(Message::Close(_))) | Some(Err(_)) => break,
                _ => {}
            },
        }
    }
}

async fn send(socket: &mut WebSocket, value: Value) -> Result<(), axum::Error> {
    socket.send(Message::Text(value.to_string().into())).await
}