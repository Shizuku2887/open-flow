package com.shizuku.openflow.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.MainActivity
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.net.StateClient
import com.shizuku.openflow.restore.RestoreEngine

/**
 * 小组件点某一行时的一次性「弹射器」Activity。
 *
 * 为什么不直接在广播里 startActivity：Android 10+ 的后台启动限制会把我们的
 * `startActivity(B 站)` 静默拦掉（实测：日志正常、B 站不出现）。而**由桌面通过
 * PendingIntent 拉起的 Activity 属于前台**，它再启动 B 站是被允许的。
 *
 * 所以这里挂一个主题透明的空 Activity：拿到设备 → 通知源端暂停 → 直接打开 B 站 →
 * 立刻 finish()。用户看不到 OpenFlow 的界面，观感就是「点卡片直接进 B 站」。
 */
class WidgetTakeoverActivity : Activity() {

    companion object {
        const val EXTRA_DEVICE = "widget_takeover_device"

        fun intentFor(ctx: Context, deviceId: String): Intent =
            Intent(ctx, WidgetTakeoverActivity::class.java).putExtra(EXTRA_DEVICE, deviceId)
    }

    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val deviceId = intent?.getStringExtra(EXTRA_DEVICE)?.takeIf { it.isNotBlank() }
        if (deviceId == null) {
            finish()
            return
        }
        val app = applicationContext
        Thread {
            val state = try {
                FlowWidget.cached(app).firstOrNull { it.deviceId == deviceId }
            } catch (t: Throwable) {
                null
            }
            if (state == null) {
                ui.post {
                    Toast.makeText(app, "设备已离线，无法接管", Toast.LENGTH_SHORT).show()
                    finish()
                }
                return@Thread
            }
            // 先给源端排 pause（失败不影响打开）
            ack(app, state)
            ui.post {
                open(app, state)
                finish()
            }
        }.start()
    }

    private fun open(ctx: Context, state: FlowState) {
        val live = state.live && state.roomId != null
        val ok = when {
            live -> RestoreEngine.openLiveRoom(ctx, state.roomId!!)
            !state.bvid.isNullOrBlank() -> RestoreEngine.openContent(ctx, state.bvid, state.p)
            else -> false
        }
        if (!ok) {
            CaptureEngine.log("小组件接管：直接打开失败，退到应用内接管")
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_TAKEOVER_DEVICE, state.deviceId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (t: Throwable) {
                Toast.makeText(ctx, "无法打开，请进应用接管", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 告诉后端「我接管了」：普通设备会让源端排一条 pause；公用设备转成待确认。 */
    private fun ack(ctx: Context, state: FlowState) {
        val base = AppPrefs.backendUrl(ctx)
        if (base.isBlank()) return
        val live = state.live && state.roomId != null
        if (!live && state.bvid.isNullOrBlank()) return
        try {
            val outcome = StateClient.takeover(
                base = base,
                token = AppPrefs.deviceToken(ctx),
                bvid = if (live) null else state.bvid,
                roomId = if (live) state.roomId else null,
                fromDeviceId = AppPrefs.deviceId(ctx),
            )
            CaptureEngine.log(
                "小组件接管 ${state.deviceId}" +
                    (if (live) " 直播间 ${state.roomId}" else " ${state.bvid}") +
                    "：" + (if (outcome.ok) outcome.message else "声明失败 ${outcome.message}")
            )
        } catch (t: Throwable) {
            CaptureEngine.log("小组件接管声明异常：${t.message}")
        }
    }
}