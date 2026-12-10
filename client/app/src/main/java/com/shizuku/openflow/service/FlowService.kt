package com.shizuku.openflow.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.MainActivity
import com.shizuku.openflow.R
import com.shizuku.openflow.bili.BiliCaptureSite
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.widget.FlowWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 采集常驻服务：前台服务 + 常驻通知（保活的第一道防线），
 * 顺带把内置中继拉起来（如果开了）。
 */
class FlowService : Service() {

    companion object {
        private const val CHANNEL_ID = "openflow_status"
        private const val ALERT_CHANNEL_ID = "openflow_alert"
        private const val NOTI_ID = 1001
        private const val ALERT_NOTI_ID = 1002

        @Volatile
        var alive: Boolean = false
            private set

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, FlowService::class.java))
            } catch (t: Throwable) {
                CaptureEngine.log("启动前台服务失败：${t.message}")
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, FlowService::class.java))
            } catch (t: Throwable) {
                CaptureEngine.log("停止前台服务失败：${t.message}")
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastNotiText: String = ""
    private var lastAlertId: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startAsForeground(buildNotification("正在等待 B 站播放会话…"))
        alive = true

        CaptureEngine.start(applicationContext, BiliCaptureSite)

        scope.launch {
            CaptureEngine.state.collect { st -> updateNotification(st) }
        }

        scope.launch {
            CaptureEngine.pending.collect { items -> alertPending(items) }
        }

        // 桌面小组件：每 15 秒同步一次设备列表（服务活着时组件就一直是新的）
        scope.launch {
            while (true) {
                try {
                    withContext(Dispatchers.IO) { FlowWidget.sync(applicationContext) }
                    FlowWidget.refresh(applicationContext, force = true)
                } catch (t: Throwable) {
                    // 后端不可达就沿用旧缓存
                }
                delay(15_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!CaptureEngine.running.value) CaptureEngine.start(applicationContext, BiliCaptureSite)
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        CaptureEngine.stop()
        scope.cancel()
        CaptureEngine.log("前台服务销毁")
        super.onDestroy()
    }

    /** 公用设备请求接续时发一条高优先级通知，点进 App 里确认。 */
    private fun alertPending(items: List<com.shizuku.openflow.model.PendingTakeover>) {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val first = items.firstOrNull()
        if (first == null) {
            if (lastAlertId != 0L) {
                mgr.cancel(ALERT_NOTI_ID)
                lastAlertId = 0L
            }
            return
        }
        if (lastAlertId == first.id) return
        lastAlertId = first.id

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                ALERT_CHANNEL_ID,
                "接管确认",
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = "公用设备请求接续时需要你确认" }
            mgr.createNotificationChannel(ch)
        }

        val who = first.fromDeviceId.ifBlank { "公用设备" }
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle("「$who」想接续你的播放")
            .setContentText("点开 App 确认是否把进度交给它")
            .setSmallIcon(R.drawable.ic_stat_flow)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        mgr.notify(ALERT_NOTI_ID, notification)
        CaptureEngine.log("收到 $who 的接续请求，已通知")
    }

    private fun startAsForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTI_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTI_ID, notification)
            }
        } catch (t: Throwable) {
            CaptureEngine.log("前台服务提升失败：${t.message}")
            stopSelf()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "流转状态",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示当前采集到的播放状态"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(ch)
    }

    private fun updateNotification(state: FlowState?) {
        val text = when {
            state == null -> "正在等待 B 站播放会话…"
            !state.active && state.playState == 0 -> "没有 B 站播放会话"
            else -> {
                val pos = state.positionSecAt().toLong()
                val label = state.title ?: state.bvid ?: "未知内容"
                val playing = if (state.isPlaying) "播放中" else "已暂停"
                "$label · $playing · ${mmss(pos)} / ${if (state.durSec > 0) mmss(state.durSec) else "--:--"}"
            }
        }
        if (text == lastNotiText) return
        lastNotiText = text
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        mgr.notify(NOTI_ID, buildNotification(text))
    }

    private fun mmss(sec: Long): String {
        val s = sec.coerceAtLeast(0)
        val m = s / 60
        val r = s % 60
        return "%d:%02d".format(m, r)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OpenFlow 采集")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_flow)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}