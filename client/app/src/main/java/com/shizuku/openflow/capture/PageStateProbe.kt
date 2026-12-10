package com.shizuku.openflow.capture

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/** 站点当前页面的三种类型；具体哪个类名对应哪一种，由站点自己的 [CaptureSite.classifyPage] 决定 */
enum class PageKind { LIVE, VIDEO, BROWSE, UNKNOWN }

/**
 * 通用前台探测：用 UsageStats（需要用户在系统设置里授予"使用情况访问"）回答两件事 ——
 *   1. 目标站点是不是在前台；
 *   2. 它最近一次 ACTIVITY_RESUMED 是哪个 Activity、什么时刻。
 *
 * 页面类型怎么解释交给站点（`className → PageKind`）。
 * 防抖：连续两次采样一致才切换，避免刚切页时误判。
 */
object PageStateProbe {
    private const val WINDOW_MS = 10 * 60 * 1000L
    private var lastKind = PageKind.UNKNOWN
    private var pendingKind = PageKind.UNKNOWN
    private var pendingCount = 0

    /** 目标站点最近一次 ACTIVITY_RESUMED 的时间（用于判断"刚进了新页面"） */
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

    /** 当前页面类型（带防抖）+ 站点是否在前台 */
    fun snapshot(
        ctx: Context,
        packages: Collection<String>,
        classify: (String?) -> PageKind,
    ): Pair<PageKind, Boolean> {
        if (!hasPermission(ctx)) return PageKind.UNKNOWN to false
        val (rawKindNow, foreground) = rawKind(ctx, packages, classify)
        if (!foreground) {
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
    fun current(ctx: Context, packages: Collection<String>, classify: (String?) -> PageKind): PageKind =
        snapshot(ctx, packages, classify).first

    private fun rawKind(
        ctx: Context,
        packages: Collection<String>,
        classify: (String?) -> PageKind,
    ): Pair<PageKind, Boolean> {
        val targets = packages.toSet()
        val events = try {
            val manager = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            manager.queryEvents(now - WINDOW_MS, now)
        } catch (t: Throwable) {
            return PageKind.UNKNOWN to false
        } ?: return PageKind.UNKNOWN to false

        var siteClass: String? = null
        var siteAt = 0L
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
            if (event.packageName in targets && event.timeStamp >= siteAt) {
                siteAt = event.timeStamp
                siteClass = event.className
            }
        }
        val foreground = lastPackage != null && lastPackage in targets
        if (siteAt > 0L) lastResumeAt = siteAt
        return classify(siteClass) to foreground
    }
}