package com.shizuku.openflow.bili

import android.content.Context
import kotlin.math.abs

/**
 * 直播间租约：把「本机进入直播页的时刻」和账号观看历史里的一条记录配对，
 * 配对成功就在这次页面会话里固定使用它 —— 别的设备后进入把历史顶掉也不影响本机。
 *
 * 这是 B 站特供：房间号只能靠观看历史反查，而历史是账号级、last-write-wins 的。
 */
internal data class LiveLease(
    val roomId: Long,
    val title: String?,
    val up: String?,
    /** 配对依据的进入时刻（PageStateProbe.lastResumeAt，0 表示没有使用情况权限） */
    val anchorAt: Long,
    val pairedAt: Long,
    val expiresAt: Long,
    /** strong = 进入窗口内直接配上；wide/content/fresh = 靠内容或"刚打开"补配 */
    val strength: String,
)

/**
 * 租约的会话态机：续期、失效、配对都在这里。
 * 只服务 B 站直播页，所以放在 bili 包，通用采集层不认它。
 */
internal class LiveLeaseTracker(private val log: (String) -> Unit) {

    /** 进入直播页后多久内读到的历史条目算「强配对」 */
    private val pairStrongMs = 30_000L
    /** 超过这个时间还没配上，就只能靠 UP/标题补配 */
    private val pairWindowMs = 180_000L
    /** view_at 与本机进入时刻允许的最大偏差（B 站写入延迟 + 时钟漂移） */
    private val pairSkewMs = 90_000L
    /** 租约最长沿用时间（同一页面会话内） */
    private val leaseTtlMs = 10 * 60_000L
    /** active=false 持续多久视为离开直播 */
    private val leaseIdleMs = 5 * 60_000L
    /** 没配上时多久才重试一次历史接口 */
    private val probeIntervalMs = 45_000L

    var lease: LiveLease? = null
        private set

    /** 最近一次配对到的标题/UP（会话缺失时用来补展示） */
    var historyTitle: String? = null
        private set
    var historyUp: String? = null
        private set

    /** 上一次直播页的进入时刻，用来判断"是不是又进了新页面" */
    private var lastAnchorAt = 0L
    /** 直播页上「已无播放」开始的时刻 */
    private var idleSince = 0L
    private var lastProbeAt = 0L

    fun reset() {
        lease = null
        idleSince = 0L
        lastProbeAt = 0L
    }

    /**
     * 拿本机这次直播会话的房间号：已有租约就直接用，没有就尝试从观看历史里配对。
     *
     * 配对的判据是「本机进入时刻」和「历史条目的 view_at」，不是"最新一条"——
     * 两台设备播不同直播间时，先进入的那台已经在进入时配好并固定住，
     * 后进入那台把历史顶掉也影响不到它。
     */
    suspend fun ensure(
        ctx: Context,
        titleHint: String?,
        upHint: String?,
        enterAt: Long,
        active: Boolean,
    ): LiveLease? {
        val now = System.currentTimeMillis()

        // 又进了新的直播页（RESUMED 时刻往前走了）：旧租约作废，重新配
        if (enterAt > 0L && enterAt > lastAnchorAt + 1500L) {
            if (lease != null) log("租约：进入新的直播页，旧房间 ${lease?.roomId} 作废")
            lease = null
            lastAnchorAt = enterAt
            lastProbeAt = 0L
        }

        // 离开播放很久了：别拿旧租约继续骗人
        if (!active) {
            if (idleSince == 0L) idleSince = now
            val current = lease
            if (current != null && now - idleSince >= leaseIdleMs) {
                log("租约：直播已停 ${(now - idleSince) / 1000}s，房间 ${current.roomId} 作废")
                lease = null
                lastProbeAt = 0L
            }
        } else {
            idleSince = 0L
        }

        val current = lease
        if (current != null && stillValid(current, now, titleHint, upHint)) {
            return current
        }
        if (current != null) {
            log("租约：房间 ${current.roomId} 与本机内容不符，作废重配")
            lease = null
            lastProbeAt = 0L
        }

        val paired = pairFromHistory(ctx, titleHint, upHint, enterAt, now) ?: return null
        lease = paired
        historyTitle = paired.title
        historyUp = paired.up ?: upHint
        log(
            "租约：room=${paired.roomId}《${paired.title ?: "-"}》up=${paired.up ?: "-"} " +
                "（${paired.strength}，anchor=${if (paired.anchorAt > 0) "${(now - paired.anchorAt) / 1000}s 前" else "无"}）"
        )
        return paired
    }

    /** 租约还有效吗：没过期，并且本机看到的标题/UP 没变 */
    private fun stillValid(lease: LiveLease, now: Long, titleHint: String?, upHint: String?): Boolean {
        if (now >= lease.expiresAt) return false
        val up = specificUp(upHint)
        if (up != null && !lease.up.isNullOrBlank() && !looselySame(up, lease.up)) return false
        val title = specificTitle(titleHint)
        if (title != null && !lease.title.isNullOrBlank() && !looselySame(title, lease.title)) {
            // 强配对是靠"进入时刻"对上的，房名后来被主播改了并不代表换了房间；
            // 靠内容配上的才需要内容一直对得上。
            return lease.strength == "strong"
        }
        return true
    }

    /**
     * 从观看历史里挑一条「属于本机这次进入」的记录。
     * 顺序：先看 view_at 和本机进入时刻的偏差，再退回 UP/标题匹配。
     */
    private suspend fun pairFromHistory(
        ctx: Context,
        titleHint: String?,
        upHint: String?,
        enterAt: Long,
        now: Long,
    ): LiveLease? {
        val cookie = BiliAuth.cookie(ctx) ?: return null
        if (now - lastProbeAt < probeIntervalMs) return null
        lastProbeAt = now

        val entry = BiliHistory.latestLive(cookie) ?: run {
            log("租约：没读到直播历史（未登录 / 历史里没有直播）")
            return null
        }
        val entryAt = entry.viewAt * 1000L
        val deltaMs = if (enterAt > 0L && entryAt > 0L) abs(entryAt - enterAt) else Long.MAX_VALUE
        val titleOk = !titleHint.isNullOrBlank() && looselySame(titleHint, entry.title)
        val upOk = !upHint.isNullOrBlank() && entry.upName != null && looselySame(upHint, entry.upName)

        val strength = when {
            // 1) 就是本机进入那一刻写进去的
            deltaMs <= pairStrongMs -> "strong"
            // 2) 进入窗口内 + 内容和本机对得上（历史写入有延迟时走这条）
            deltaMs <= pairWindowMs && (titleOk || upOk) -> "wide"
            // 3) 没有进入时刻（没给使用情况访问权限）：只能靠内容匹配
            enterAt <= 0L && (titleOk || upOk) -> "content"
            // 4) 同样的兜底：刚打开、又没任何本地线索
            enterAt <= 0L && now / 1000 - entry.viewAt <= pairStrongMs / 1000 -> "fresh"
            else -> null
        }
        if (strength == null) {
            log(
                "租约：历史里最新是《${entry.title}》（view_at 差 ${if (deltaMs == Long.MAX_VALUE) "?" else "${deltaMs / 1000}s"}），" +
                    "与本机对不上，忽略"
            )
            return null
        }
        // 偏差过大但内容是匹配的，仍要提示一句：可能配对到了别的设备
        if (deltaMs != Long.MAX_VALUE && deltaMs > pairSkewMs) {
            log("租约：view_at 与本机进入时刻相差 ${deltaMs / 1000}s，靠内容匹配（$strength）")
        }
        return LiveLease(
            roomId = entry.roomId,
            title = entry.title,
            up = entry.upName,
            anchorAt = enterAt,
            pairedAt = now,
            expiresAt = now + leaseTtlMs,
            strength = strength,
        )
    }

    companion object {
        /** 直播页 metadata 里的通用文案（"哔哩哔哩 · 正在直播中"）不能当房间标题用 */
        fun specificTitle(raw: String?): String? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            if (text.contains("正在直播") || text.contains("直播中")) return null
            if (text == "直播" || text == "哔哩哔哩") return null
            return text
        }

        fun specificUp(raw: String?): String? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            if (text == "哔哩哔哩" || text.contains("正在直播") || text.contains("直播中")) return null
            return text
        }

        /** 宽松比对：去掉空白/标点后互相包含，或字符重合度过半 */
        fun looselySame(a: String?, b: String?): Boolean {
            if (a.isNullOrBlank() || b.isNullOrBlank()) return false
            val x = a.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")
            val y = b.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")
            if (x.isEmpty() || y.isEmpty()) return false
            if (x.contains(y) || y.contains(x)) return true
            val common = x.filter { it in y }.length
            return common.toDouble() / maxOf(x.length, y.length) >= 0.6
        }
    }
}

/** 文件内短名字，省得每处都写 tracker 前缀 */
internal fun specificTitle(raw: String?): String? = LiveLeaseTracker.specificTitle(raw)
internal fun specificUp(raw: String?): String? = LiveLeaseTracker.specificUp(raw)
internal fun looselySame(a: String?, b: String?): Boolean = LiveLeaseTracker.looselySame(a, b)