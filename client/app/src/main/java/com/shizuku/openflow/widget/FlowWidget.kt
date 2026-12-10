package com.shizuku.openflow.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.MainActivity
import com.shizuku.openflow.R
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.net.StateClient
import org.json.JSONArray

/**
 * 桌面小组件：列出「其他设备正在播放」的内容，点某一行直接接管。
 *
 * 数据来源：`GET /api/flow/devices` 的结果，按 FlowState 的线上 JSON 缓存在
 * SharedPreferences（`widgetCache`）里。缓存的是原始字段，进度在渲染时用
 * `positionSecAt()` 现算，所以组件刷新那一刻的进度是准的。
 *
 * 刷新时机：
 *   - 系统下发 APPWIDGET_UPDATE（开机、添加、系统节流后的周期更新，最短 30 分钟）
 *   - FlowService 每 15 秒同步一次（采集服务活着时）
 *   - 应用在前台时 HomeScreen 每次轮询（2 秒）顺手推缓存，渲染做 10 秒节流
 */
class FlowWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        render(context, force = true)
        // 系统回调里不能长期占用主线程，用 goAsync + 后台线程拉一次最新数据
        val pending = goAsync()
        Thread {
            try {
                sync(context)
            } catch (t: Throwable) {
                // 网络失败就沿用旧缓存
            } finally {
                render(context, force = true)
                pending.finish()
            }
        }.start()
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        render(context, force = true)
    }

    companion object {
        private const val MAX_ROWS = 3
        private const val RENDER_MIN_INTERVAL_MS = 10_000L

        @Volatile
        private var lastRenderAt = 0L

        /** 拉一次后端设备列表，写入缓存（阻塞，调用方放 IO 线程）。 */
        fun sync(ctx: Context) {
            val base = AppPrefs.backendUrl(ctx)
            val token = AppPrefs.deviceToken(ctx)
            if (base.isBlank() || token.isBlank()) return
            val list = StateClient.listDevices(base, token)
            cache(ctx, list)
        }

        /** 把某次设备列表写进缓存；有变化就刷新组件。 */
        fun push(ctx: Context, devices: List<FlowState>) {
            if (cache(ctx, devices)) render(ctx, force = false)
        }

        /** 重画所有小组件实例（force=false 时按 10 秒节流）。 */
        fun refresh(ctx: Context, force: Boolean = true) = render(ctx, force)

        /** 缓存里的设备（其他设备，最多 3 台）。 */
        fun cached(ctx: Context): List<FlowState> {
            val raw = AppPrefs.widgetCache(ctx)
            if (raw.isBlank()) return emptyList()
            return try {
                FlowState.listFromJson(JSONArray(raw))
            } catch (t: Throwable) {
                emptyList()
            }
        }

        private fun cache(ctx: Context, devices: List<FlowState>): Boolean {
            val selfId = AppPrefs.deviceId(ctx)
            val visible = devices
                .filter { it.deviceId != selfId }
                .filter { it.active || it.live || !it.title.isNullOrBlank() || !it.bvid.isNullOrBlank() }
                .take(MAX_ROWS)
            val arr = JSONArray()
            visible.forEach { arr.put(it.toJson()) }
            val json = arr.toString()
            if (json == AppPrefs.widgetCache(ctx)) return false
            AppPrefs.setWidgetCache(ctx, json)
            return true
        }

        private fun render(ctx: Context, force: Boolean) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = try {
                mgr.getAppWidgetIds(ComponentName(ctx, FlowWidget::class.java))
            } catch (t: Throwable) {
                return
            }
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis()
            if (!force && now - lastRenderAt < RENDER_MIN_INTERVAL_MS) return
            lastRenderAt = now
            val views = buildViews(ctx)
            ids.forEach { id ->
                try {
                    mgr.updateAppWidget(id, views)
                } catch (t: Throwable) {
                    // 单个实例更新失败不影响其他实例
                }
            }
        }

        private fun buildViews(ctx: Context): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.flow_widget)
            val devices = cached(ctx)
            val configured = AppPrefs.backendUrl(ctx).isNotBlank() &&
                AppPrefs.deviceToken(ctx).isNotBlank()

            // 点击分区：空白处/标题栏 → 打开应用；某一行 → 直接接管那台设备。
            // （根布局必须有 handler：部分启动器点空白区域时只会走到根上）
            rv.setOnClickPendingIntent(R.id.widget_root, openApp(ctx, null, 0))
            rv.setOnClickPendingIntent(R.id.widget_header, openApp(ctx, null, 0))

            val stamp = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date())
            rv.setTextViewText(
                R.id.widget_footer,
                if (devices.isEmpty()) {
                    "点卡片打开应用 · 更新 $stamp"
                } else {
                    "点一行接管 · 更新 $stamp"
                },
            )

            when {
                !configured -> {
                    rv.setTextViewText(R.id.widget_status, "")
                    rv.setTextViewText(R.id.widget_body, ctx.getString(R.string.widget_state_no_backend))
                    rv.setViewVisibility(R.id.widget_body, android.view.View.VISIBLE)
                }

                devices.isEmpty() -> {
                    rv.setTextViewText(R.id.widget_status, "")
                    rv.setTextViewText(R.id.widget_body, ctx.getString(R.string.widget_state_empty))
                    rv.setViewVisibility(R.id.widget_body, android.view.View.VISIBLE)
                }

                else -> {
                    rv.setViewVisibility(R.id.widget_body, android.view.View.GONE)
                    val playing = devices.count { it.isPlaying || it.live }
                    rv.setTextViewText(
                        R.id.widget_status,
                        if (playing > 0) {
                            ctx.getString(R.string.widget_state_playing_count, playing)
                        } else {
                            ""
                        },
                    )
                }
            }

            val rows = intArrayOf(R.id.widget_row1, R.id.widget_row2, R.id.widget_row3)
            val titles = intArrayOf(
                R.id.widget_row1_title, R.id.widget_row2_title, R.id.widget_row3_title,
            )
            val metas = intArrayOf(
                R.id.widget_row1_meta, R.id.widget_row2_meta, R.id.widget_row3_meta,
            )
            rows.forEachIndexed { i, rowId ->
                val st = devices.getOrNull(i)
                if (st == null) {
                    rv.setViewVisibility(rowId, android.view.View.GONE)
                } else {
                    rv.setViewVisibility(rowId, android.view.View.VISIBLE)
                    rv.setTextViewText(titles[i], rowTitle(st))
                    rv.setTextViewText(metas[i], rowMeta(st))
                    // 点某一行 → 先经过一个透明的一次性 Activity，再由它直接拉起 B 站
                    // （后台广播里 startActivity 会被 BAL 拦掉，实测过）
                    rv.setOnClickPendingIntent(
                        rowId,
                        PendingIntent.getActivity(
                            ctx,
                            100 + i,
                            WidgetTakeoverActivity.intentFor(ctx, st.deviceId),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }
            }
            return rv
        }

        private fun rowTitle(st: FlowState): String =
            st.title?.takeIf { it.isNotBlank() }
                ?: st.bvid?.takeIf { it.isNotBlank() }
                ?: "(无标题)"

        private fun rowMeta(st: FlowState): String {
            val tail = st.deviceId.takeLast(4)
            return if (st.live) {
                val room = st.roomId?.let { "房间 $it" } ?: "房间未定位"
                "LIVE · $room · $tail"
            } else {
                val pos = st.positionSecAt().toLong()
                val dur = if (st.durSec > 0) mmss(st.durSec) else "--:--"
                "${mmss(pos)} / $dur · ${if (st.isPlaying) "播放中" else "已暂停"} · $tail"
            }
        }

        private fun mmss(sec: Long): String {
            val s = sec.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val r = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
        }

        private fun openApp(ctx: Context, deviceId: String?, code: Int): PendingIntent {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                if (!deviceId.isNullOrBlank()) {
                    putExtra(MainActivity.EXTRA_TAKEOVER_DEVICE, deviceId)
                }
            }
            return PendingIntent.getActivity(
                ctx,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}