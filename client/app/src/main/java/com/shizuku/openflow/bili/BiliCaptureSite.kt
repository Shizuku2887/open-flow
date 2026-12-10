package com.shizuku.openflow.bili

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.capture.CaptureSite
import com.shizuku.openflow.capture.LiveHints
import com.shizuku.openflow.capture.MediaFacts
import com.shizuku.openflow.capture.PageKind
import com.shizuku.openflow.capture.PageStateProbe
import com.shizuku.openflow.capture.SiteContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * B 站特供的采集适配。
 *
 * 通用采集层（`capture/CaptureEngine`）只通过 [CaptureSite] 跟它打交道；这里负责所有"认得出 B 站"的事：
 *   - 包名、Activity 类名 → 页面类型；
 *   - metadata 里的直播约定（ARTIST=UP、DISPLAY_SUBTITLE=房名、/bfs/live/ 封面）；
 *   - 内容解析：mediaId → aid / BV → 标题+时长搜索 → 人工校正；
 *   - 直播房间号反查（直播搜索 → UP→mid→room）与观看历史租约；
 *   - 通知兜底文本的"正在直播"判定。
 */
object BiliCaptureSite : CaptureSite {

    override val packages: List<String> = listOf(BiliAdapter.PKG, BiliAdapter.PKG_ALT)

    private val leaseTracker = LiveLeaseTracker { CaptureEngine.log(it) }

    private val _candidates = MutableStateFlow<List<SearchCandidate>>(emptyList())

    /** 搜索无精确命中时给用户点选的候选（B 站内容 ID 才有的概念） */
    val candidates: StateFlow<List<SearchCandidate>> = _candidates

    override var manualBvid: String? = null
        private set

    // ── 站点口径 ────────────────────────────────────────────────────────

    override fun classifyPage(className: String?): PageKind = BiliPages.classify(className)

    override fun liveHints(md: MediaMetadata?): LiveHints? {
        if (!BiliAdapter.isLiveMeta(md)) return null
        return LiveHints(
            title = specificTitle(BiliAdapter.roomTitle(md)) ?: specificTitle(MediaFacts.title(md)),
            upName = specificUp(BiliAdapter.upName(md)),
        )
    }

    override fun contentKey(md: MediaMetadata?, facts: MediaFacts.Snapshot, title: String?): String? {
        if (BiliAdapter.isLiveMeta(md)) {
            return "live:${BiliAdapter.upName(md).orEmpty()}|${BiliAdapter.roomTitle(md).orEmpty()}"
        }
        return when {
            !facts.mediaId.isNullOrBlank() -> "id:${facts.mediaId}"
            !title.isNullOrBlank() -> "t:$title|${facts.durMs / 1000}"
            else -> null
        }
    }

    override fun fallbackBvid(md: MediaMetadata?): String? =
        BiliAdapter.bvidFromMediaId(MediaFacts.mediaId(md))

    // ── 内容解析 ────────────────────────────────────────────────────────

    override suspend fun resolveContent(
        ctx: Context,
        md: MediaMetadata?,
        facts: MediaFacts.Snapshot,
        title: String?,
    ): SiteContent? {
        _candidates.value = emptyList()
        manualBvid = null

        return try {
            // 0) 会话本身就说是直播：UP + 房名反查房间号
            if (BiliAdapter.isLiveMeta(md)) {
                val up = BiliAdapter.upName(md)
                val roomTitle = BiliAdapter.roomTitle(md)
                val live = resolveLiveRoom(up, listOfNotNull(roomTitle))
                CaptureEngine.log(
                    "直播解析：up=${up ?: "-"} 房名=${roomTitle ?: "-"} → " +
                        (live?.let { "room=${it.roomId}《${it.title}》" } ?: "未定位房间号")
                )
                return live?.let {
                    SiteContent(live = true, title = it.title, upName = it.upName, roomId = it.roomId)
                }
            }

            // 1) mediaId 本身就是房间号
            BiliAdapter.liveRoomCandidate(facts.mediaId)?.let { room ->
                BiliApi.liveInfo(room)?.let { live ->
                    CaptureEngine.log("直播房间 ${live.roomId}《${live.title}》")
                    return SiteContent(
                        live = true,
                        title = live.title,
                        upName = live.upName,
                        roomId = live.roomId,
                    )
                }
            }

            // 2) 人工校正
            var video: BiliVideo? = null
            overrideKey(title, facts.durMs / 1000)?.let { key ->
                AppPrefs.overrideFor(ctx, key)
            }?.let { bvid ->
                manualBvid = bvid
                video = BiliApi.viewByBvid(bvid)
                CaptureEngine.log("使用人工校正 $bvid")
            }

            // 3) mediaId → aid（真机是 aid*10 + (P-1)）
            if (video == null) {
                val durSec = facts.durMs / 1000
                for (aid in BiliAdapter.aidCandidates(facts.mediaId)) {
                    val cand = BiliApi.viewByAid(aid) ?: continue
                    if (durSec > 0 && !cand.durationMatches(durSec, 3L)) continue
                    video = cand
                    break
                }
            }

            // 4) mediaId 直接是 BV
            if (video == null) {
                BiliAdapter.bvidFromMediaId(facts.mediaId)?.let { bvid ->
                    video = BiliApi.viewByBvid(bvid)
                }
            }

            // 5) 标题 + 时长搜索
            if (video == null && !title.isNullOrBlank()) {
                val durSec = facts.durMs / 1000
                video = BiliApi.searchByTitle(title, durSec)
                if (video == null) {
                    val cands = BiliApi.candidates(title, durSec)
                    _candidates.value = cands
                    if (cands.isNotEmpty()) {
                        CaptureEngine.log("搜索无精确命中，给出 ${cands.size} 个候选")
                    }
                }
            }

            val videoNow = video
            if (videoNow == null && !title.isNullOrBlank()) {
                CaptureEngine.log("未定位到 BV，退化为标题展示：$title")
            }
            videoNow?.let { toContent(it, facts.track) }
        } catch (t: Throwable) {
            CaptureEngine.log("内容解析失败：${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    /** 直播分支的每采样解析：已解析内容优先，缺房间号时走观看历史租约 */
    override suspend fun liveContent(
        ctx: Context,
        md: MediaMetadata?,
        resolved: SiteContent?,
        active: Boolean,
    ): SiteContent {
        val hints = liveHints(md)
        // 会话里已经有房间号（UP/标题反查命中）就不用查历史；
        // 只有拿不到时才走租约（进入时刻配对 + 本页面内固定）
        val lease = if (resolved?.roomId == null) {
            leaseTracker.ensure(
                ctx = ctx,
                titleHint = resolved?.title ?: hints?.title,
                upHint = resolved?.upName ?: hints?.upName,
                enterAt = PageStateProbe.lastResumeAt,
                active = active,
            )
        } else {
            null
        }
        return SiteContent(
            live = true,
            title = resolved?.title ?: lease?.title ?: hints?.title,
            upName = resolved?.upName ?: lease?.up ?: hints?.upName,
            roomId = resolved?.roomId?.takeIf { it > 0L } ?: lease?.roomId,
        )
    }

    /** 页面已确认是直播间：房间号走租约（进入时刻配对 + 本页面内固定） */
    override suspend fun resolveLivePage(
        ctx: Context,
        md: MediaMetadata?,
        enterAt: Long,
        active: Boolean,
    ): SiteContent {
        // 通用标题（"哔哩哔哩 · 正在直播中"）当不了房名，过滤掉
        val title = specificTitle(MediaFacts.title(md)) ?: specificTitle(BiliAdapter.roomTitle(md))
        val up = specificUp(BiliAdapter.upName(md))
        val lease = leaseTracker.ensure(
            ctx = ctx,
            titleHint = title,
            upHint = up,
            enterAt = enterAt,
            active = active,
        )
        return SiteContent(
            live = true,
            title = title ?: lease?.title ?: leaseTracker.historyTitle,
            upName = up ?: lease?.up ?: leaseTracker.historyUp,
            roomId = lease?.roomId,
        )
    }

    /** 页面已确认是视频，但拿不到播放会话：用观看历史兜底标题/进度 */
    override suspend fun resolveVideoPage(ctx: Context): SiteContent? {
        val cookie = BiliAuth.cookie(ctx) ?: return null
        val entry = BiliHistory.latestVideo(cookie) ?: return null
        return SiteContent(
            title = entry.title,
            bvid = entry.bvid,
            upName = entry.author,
            durSec = entry.durationSec,
            positionMs = entry.progressSec * 1000,
            seekable = entry.durationSec > 0,
        )
    }

    /** 通知兜底：B 站前台没 session 时，用通知文本推一条直播状态 */
    override suspend fun resolveFromNotification(
        ctx: Context,
        title: String?,
        text: String?,
    ): SiteContent? {
        val blob = listOfNotNull(title, text).joinToString(" ")
        if (blob.isBlank()) return null
        if (!blob.contains("正在直播") && !blob.contains("直播中")) return null

        val up = title?.takeIf { it.isNotBlank() && !it.contains("直播") && it != "哔哩哔哩" }
        val roomTitle = text?.takeIf { it.isNotBlank() }
        val live = resolveLiveRoom(up, listOfNotNull(roomTitle))
        return SiteContent(
            live = true,
            title = live?.title ?: roomTitle ?: title,
            upName = live?.upName ?: up,
            roomId = live?.roomId,
        )
    }

    /**
     * 直播间解析链：正在直播搜索 → UP 名查 mid → mid 查房间。
     */
    private suspend fun resolveLiveRoom(up: String?, titles: List<String>): BiliLive? {
        val generics = setOf(
            "推荐", "热门", "发现", "关注", "搜索", "我的", "分区", "娱乐", "游戏",
            "直播", "全部", "排行榜", "活动", "首页", "更多",
        )
        val safeTitles = titles.filter { it.length >= 3 && it !in generics }
        for (t in safeTitles.take(3)) {
            val found = BiliApi.findLiveRoom(up, t)
            if (found != null) return found
        }
        if (up != null) {
            return BiliApi.roomByUname(up)
        }
        return null
    }

    private fun toContent(video: BiliVideo, track: Int): SiteContent {
        val page = video.page(track)
        return SiteContent(
            live = false,
            title = video.title,
            bvid = video.bvid,
            cid = page?.cid ?: video.cid,
            page = track,
            pageCount = video.pageCount,
            partName = page?.part?.takeIf { it.isNotBlank() },
            durSec = page?.durationSec ?: video.durationSec,
        )
    }

    // ── 人工校正 ────────────────────────────────────────────────────────

    /** 人工点选候选：记住 title|dur → bvid，下次同样的内容直接命中 */
    override fun applyManual(ctx: Context, title: String?, durSec: Long, bvid: String) {
        val key = overrideKey(title, durSec)
        if (key != null) {
            AppPrefs.setOverride(ctx, key, bvid)
            CaptureEngine.log("人工校正已记住：$bvid")
        }
        manualBvid = bvid
    }

    private fun overrideKey(title: String?, durSec: Long): String? =
        if (!title.isNullOrBlank()) "t:$title|$durSec" else null

    // ── 会话态 ──────────────────────────────────────────────────────────

    override fun onLeavePlayback() {
        leaseTracker.reset()
    }

    override fun selfCheck(controller: MediaController): String {
        val md = controller.metadata
        val base = MediaFacts.describe(controller)
        return base +
            " aidCand=" + BiliAdapter.aidCandidates(MediaFacts.mediaId(md)).joinToString(",") +
            " pHint=" + (BiliAdapter.pageHint(MediaFacts.mediaId(md)) ?: "-")
    }
}