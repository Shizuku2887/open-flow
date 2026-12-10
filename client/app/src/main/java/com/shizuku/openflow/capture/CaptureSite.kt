package com.shizuku.openflow.capture

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController

/** 站点在自己的元数据里给出的直播线索（已过滤掉站点通用文案） */
data class LiveHints(
    val title: String?,
    val upName: String?,
)

/**
 * 站点解析出来的「这次在放什么」。
 *
 * 通用采集层拿它去拼 [com.shizuku.openflow.model.FlowState]：
 * 设备/时间/序号/播放态这些通用字段由采集层填，内容字段全部来自这里。
 */
data class SiteContent(
    /** 这次是直播（没有 bvid/cid，只有 roomId） */
    val live: Boolean = false,
    val title: String? = null,
    val upName: String? = null,
    val roomId: Long? = null,
    val bvid: String? = null,
    val cid: String? = null,
    /** 第几 P（会话里没有时由站点按 track 补） */
    val page: Int = 1,
    val pageCount: Int = 1,
    val partName: String? = null,
    /** 时长（网页兜底时用；会话自己有 duration 时以会话为准） */
    val durSec: Long = 0L,
    /** 历史兜底给的进度（毫秒）；会话有用会话的 */
    val positionMs: Long? = null,
    val seekable: Boolean? = null,
)

/**
 * 站点适配接口：通用采集层（[CaptureEngine]）只认它，不认具体是哪家 App。
 *
 * 通用部分（NLS 拿会话、通知、前台页面、音频占用、进度外推、上报节流）在 `capture` 包里；
 * 站点特供部分（包名、metadata 约定、内容 ID 解析、直播房间号反查、观看历史配对）由实现方提供，
 * 目前只有 [com.shizuku.openflow.bili.BiliCaptureSite]。
 */
interface CaptureSite {

    /** 站点包名；第一个是主包名（上报里的 app 字段用它） */
    val packages: List<String>

    /** UsageStats 里 ACTIVITY_RESUMED 的 className → 页面类型 */
    fun classifyPage(className: String?): PageKind

    /** 元数据里的直播线索；不是直播返回 null */
    fun liveHints(md: MediaMetadata?): LiveHints?

    /** 内容解析的缓存键；拿不到任何线索时返回 null（`title` 是已经过通知兜底的标题） */
    fun contentKey(md: MediaMetadata?, facts: MediaFacts.Snapshot, title: String?): String?

    /** 解析「这次在放什么」。实现内部自己切 IO 线程，别阻塞调用方。 */
    suspend fun resolveContent(
        ctx: Context,
        md: MediaMetadata?,
        facts: MediaFacts.Snapshot,
        title: String?,
    ): SiteContent?

    /**
     * 直播分支的每采样解析：把已解析内容和站点自己的会话态合并。
     * 需要"每采样都问一次"的判定（比如直播间租约的续期/失效）放在这里。
     */
    suspend fun liveContent(
        ctx: Context,
        md: MediaMetadata?,
        resolved: SiteContent?,
        active: Boolean,
    ): SiteContent

    /** 页面已确认是直播页（会话可能缺失）时定位内容 */
    suspend fun resolveLivePage(
        ctx: Context,
        md: MediaMetadata?,
        enterAt: Long,
        active: Boolean,
    ): SiteContent?

    /** 页面已确认是视频、但没有会话时用历史兜底 */
    suspend fun resolveVideoPage(ctx: Context): SiteContent?

    /** 通知兜底；null = 这条通知不算"正在播" */
    suspend fun resolveFromNotification(ctx: Context, title: String?, text: String?): SiteContent?

    /** 人工指定的内容 ID（会话里拿不到 ID 时用户点选一次） */
    val manualBvid: String?

    /** mediaId 里直接编码了内容 ID 时的兜底提取 */
    fun fallbackBvid(md: MediaMetadata?): String?

    /** 人工校正：记住「标题+时长 → 内容 ID」 */
    fun applyManual(ctx: Context, title: String?, durSec: Long, bvid: String)

    /** 退出播放：清掉站点自己维护的会话态（直播间租约、历史标题等） */
    fun onLeavePlayback()

    /** 诊断页自检 */
    fun selfCheck(controller: MediaController): String
}