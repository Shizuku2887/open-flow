package com.shizuku.openflow.model

/** 公用设备发起的接管请求，等待播放方确认。 */
data class PendingTakeover(
    val id: Long,
    val bvid: String,
    val fromDeviceId: String,
    val createdAt: Long,
    val expiresAt: Long,
)

/** 发起接管的结果。 */
data class TakeoverOutcome(
    val ok: Boolean,
    val pending: Boolean = false,
    val matched: Int = 0,
    val message: String = "",
)