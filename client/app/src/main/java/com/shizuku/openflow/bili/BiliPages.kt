package com.shizuku.openflow.bili

import com.shizuku.openflow.capture.PageKind

/**
 * B 站 Activity 类名 → 页面类型。
 * 判据是 UsageStats 里 ACTIVITY_RESUMED 的 className：
 *   LiveRoom                   → 直播间
 *   UnitedBizDetails / Detail  → 视频详情
 *   MainActivityV2             → 浏览页
 *   IntentHandler              → deeplink 中转，忽略等下一跳
 *
 * 采集侧的 UsageStats 读取是通用的（`capture/PageStateProbe`），只有这张映射表是 B 站特供。
 */
object BiliPages {
    fun classify(className: String?): PageKind {
        val cls = className ?: return PageKind.UNKNOWN
        return when {
            cls.contains("LiveRoom", ignoreCase = true) -> PageKind.LIVE
            cls.contains("UnitedBizDetails", ignoreCase = true) -> PageKind.VIDEO
            cls.contains("Detail", ignoreCase = true) -> PageKind.VIDEO
            cls.contains("IntentHandler", ignoreCase = true) -> PageKind.UNKNOWN
            cls.contains("MainActivity", ignoreCase = true) -> PageKind.BROWSE
            else -> PageKind.UNKNOWN
        }
    }
}