package com.shizuku.openflow.capture

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.shizuku.openflow.bili.BiliAdapter

/** B 站当前页面的三种类型 */
enum class PageKind { LIVE, VIDEO, BROWSE, UNKNOWN }

/**
 * 用 UsageStats（需要用户在系统设置里授予"使用情况访问"）判断 B 站前台是哪个页面。
 *
 * 判据是 ACTIVITY_RESUMED 事件的 className：
 *   LiveRoom        → 直播间
 *   UnitedBizDetails / Detail → 视频详情
 *   MainActivityV2  → 浏览页
 *   IntentHandler   → deeplink 中转，忽略等下一跳
 *
 * 防抖：连续两次采样一致才切换，避免刚切页时误判。
 */
object PageStateProbe {
    private const val WINDOW_MS = 10 * 60 * 1000L
    private var lastKind = PageKind.UNKNOWN
    private var pendingKind = PageKind.UNKNOWN
    private var pendingCount = 0

    /** B 站最近一次 ACTIVITY_RESUMED 的时间（用于判断"刚进了新页面"） */
    @Volatile
    var lastResumeAt: Long = 0L
        private set

    fun hasPermission(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = ops.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            ctx.packageName,
        )
        mode == AppOpsManager.MODE_ALLOWED
    } catch (t: Throwable) {
        false
    }

    /** 当前页面类型（带防抖）+ B 站是否在前台 */
    fun snapshot(ctx: Context): Pair<PageKind, Boolean> {
        if (!hasPermission(ctx)) return PageKind.UNKNOWN to false
        val (rawKindNow, biliForeground) = rawKind(ctx)
        if (!biliForeground) {
            lastKind = PageKind.UNKNOWN
            pendingKind = PageKind.UNKNOWN
            pendingCount = 0
            return PageKind.UNKNOWN to false
        }
        val raw = rawKindNow
        if (raw == PageKind.UNKNOWN) return lastKind to true
        if (raw == pendingKind) {
            pendingCount += 1
        } else {
            pendingKind = raw
            pendingCount = 1
        }
        if (pendingCount >= 2) {
            lastKind = raw
        }
        return lastKind to true
    }

    /** 当前页面类型（带防抖）；没权限时返回 UNKNOWN */
    fun current(ctx: Context): PageKind = snapshot(ctx).first

    private fun rawKind(ctx: Context): Pair<PageKind, Boolean> {
        val events = try {
            val manager = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            manager.queryEvents(now - WINDOW_MS, now)
        } catch (t: Throwable) {
            return PageKind.UNKNOWN to false
        } ?: return PageKind.UNKNOWN to false

        var biliClass: String? = null
        var biliAt = 0L
        var lastPackage: String? = null
        var lastAt = 0L
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            if (event.timeStamp >= lastAt) {
                lastAt = event.timeStamp
                lastPackage = event.packageName
            }
            if (event.packageName == BiliAdapter.PKG && event.timeStamp >= biliAt) {
                biliAt = event.timeStamp
                biliClass = event.className
            }
        }
        val biliForeground = lastPackage == BiliAdapter.PKG
        if (biliAt > 0L) lastResumeAt = biliAt
        val cls = biliClass ?: return PageKind.UNKNOWN to biliForeground
        val kind = when {
            cls.contains("LiveRoom", ignoreCase = true) -> PageKind.LIVE
            cls.contains("UnitedBizDetails", ignoreCase = true) -> PageKind.VIDEO
            cls.contains("Detail", ignoreCase = true) -> PageKind.VIDEO
            cls.contains("IntentHandler", ignoreCase = true) -> PageKind.UNKNOWN
            cls.contains("MainActivity", ignoreCase = true) -> PageKind.BROWSE
            else -> PageKind.UNKNOWN
        }
        return kind to biliForeground
    }
}