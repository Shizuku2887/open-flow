package com.shizuku.openflow.capture

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.service.notification.NotificationListenerService
import com.shizuku.openflow.bili.BiliAdapter
import com.shizuku.openflow.service.FlowNotificationListener

/**
 * NLS 服务的进程内句柄。
 *
 * 公开 API 路径：
 *   `MediaSessionManager.getActiveSessions(ComponentName)`
 * 只要本应用是被用户启用的通知监听器，就能拿到 List<MediaController>，
 * 不需要 MEDIA_CONTENT_CONTROL 这个签名级权限。
 *
 * Controller 既能读（PlaybackState / MediaMetadata），也能写（TransportControls.seekTo）。
 */
object PlaybackBridge {
    @Volatile
    private var listener: NotificationListenerService? = null

    /** 最近一次取会话失败的原因，供自检显示 */
    @Volatile
    var lastError: String? = null
        private set

    fun attach(service: NotificationListenerService) {
        listener = service
        lastError = null
    }

    fun detach(service: NotificationListenerService) {
        if (listener === service) listener = null
    }

    val attached: Boolean get() = listener != null

    fun sessions(): List<MediaController> {
        val svc = listener
        if (svc == null) {
            lastError = "监听服务未连接"
            return emptyList()
        }
        val ctx: Context = svc.applicationContext ?: return emptyList()
        return try {
            val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return emptyList()
            val list = msm.getActiveSessions(ComponentName(ctx, svc.javaClass)) ?: emptyList()
            lastError = null
            list
        } catch (t: Throwable) {
            lastError = "${t.javaClass.simpleName}: ${t.message}"
            emptyList()
        }
    }

    /**
     * 挑「最像播放器」的那条 B 站会话：
     * B 站可能同时存在多条 MediaSession（播放器 + 别的），firstOrNull 可能挑到没 metadata 的那条，
     * 结果就是标题/进度全空。
     */
    fun biliController(): MediaController? {
        val list = sessions().filter { BiliAdapter.isTarget(it.packageName) }
        if (list.isEmpty()) return null
        if (list.size == 1) return list.first()
        return list.maxByOrNull { c ->
            val st = try { c.playbackState } catch (t: Throwable) { null }
            val md = try { c.metadata } catch (t: Throwable) { null }
            var score = 0
            if (md != null) score += 5
            if (BiliAdapter.title(md) != null) score += 1
            if (st != null) score += 1
            when (st?.state) {
                android.media.session.PlaybackState.STATE_PLAYING -> score += 3
                android.media.session.PlaybackState.STATE_BUFFERING -> score += 2
                android.media.session.PlaybackState.STATE_PAUSED -> score += 1
            }
            if (BiliAdapter.mediaId(md) != null) score += 2
            if (st != null && st.position > 0L) score += 1
            score
        }
    }

    fun allPackages(): List<String> = sessions().mapNotNull { it.packageName }

    /** B 站通知的 (title, text)，会话 metadata 缺失时的兜底信息源 */
    fun biliNotificationSnapshot(): Pair<String?, String?>? {
        val svc = listener ?: return null
        return try {
            val list = svc.activeNotifications ?: return null
            val noti = list.firstOrNull { it.packageName == BiliAdapter.PKG } ?: return null
            val extras = noti.notification?.extras ?: return null
            val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.trim()
            val text = (
                extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
                    ?: extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString()
                    ?: extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)?.toString()
                )?.trim()
            title to text
        } catch (t: Throwable) {
            lastError = "读取通知失败：${t.message}"
            null
        }
    }

    /** B 站通知里的标题（会话 metadata 被清空时的兜底） */
    fun biliNotificationText(): String? {
        val svc = listener ?: return null
        return try {
            val list = svc.activeNotifications ?: return null
            val noti = list.firstOrNull { it.packageName == BiliAdapter.PKG } ?: return null
            val extras = noti.notification?.extras ?: return null
            val candidates = listOf(
                android.app.Notification.EXTRA_TITLE,
                android.app.Notification.EXTRA_TEXT,
                android.app.Notification.EXTRA_SUB_TEXT,
                android.app.Notification.EXTRA_BIG_TEXT,
            )
            candidates.asSequence()
                .mapNotNull { extras.getCharSequence(it)?.toString() }
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() }
        } catch (t: Throwable) {
            lastError = "读取通知失败：${t.message}"
            null
        }
    }

    /** 诊断用：当前所有会话的包名/状态，或失败原因 */
    fun snapshot(): String {
        if (listener == null) return "listener=null（通知监听未连接）"
        val list = sessions()
        val noti = biliNotificationSnapshot()
        val notiText = noti?.let { (t, x) -> listOfNotNull(t, x).joinToString(" | ").take(80) } ?: "-"
        val head = "biliNoti=${if (noti != null) "1" else "0"} notiText=$notiText"
        if (list.isEmpty()) {
            return "$head sessions=0" + (lastError?.let { " err=$it" } ?: "")
        }
        return head + " " + list.joinToString(" | ") { c ->
            val st = c.playbackState
            "${c.packageName}:state=${st?.state ?: -1},pos=${st?.position ?: -1}"
        }
    }

    /** 系统偶尔会解绑监听服务；显式请求重绑一次 */
    fun rebind(ctx: Context): Boolean = try {
        NotificationListenerService.requestRebind(
            ComponentName(ctx, FlowNotificationListener::class.java)
        )
        true
    } catch (t: Throwable) {
        lastError = "rebind 失败：${t.message}"
        false
    }
}