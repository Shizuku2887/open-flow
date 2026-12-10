package com.shizuku.openflow.service

import android.service.notification.NotificationListenerService
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.capture.PlaybackBridge

/**
 * 通知使用权服务。它存在只为一件事：
 * 让 `getActiveSessions()` 能拿到 B 站的 MediaController。
 *
 * 注意：被监听的 App 无法枚举「谁在监听我」，
 * 所以这里不存在可被 B 站检测的特征。
 */
class FlowNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        PlaybackBridge.attach(this)
        CaptureEngine.log("通知使用权已连接，开始监听播放会话")
        if (AppPrefs.autoStart(this)) {
            FlowService.start(this)
        }
    }

    override fun onListenerDisconnected() {
        CaptureEngine.log("通知使用权已断开，请在系统设置里重新开启")
        PlaybackBridge.detach(this)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        PlaybackBridge.detach(this)
        super.onDestroy()
    }
}