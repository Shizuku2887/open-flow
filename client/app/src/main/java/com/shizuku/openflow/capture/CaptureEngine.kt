package com.shizuku.openflow.capture

import android.content.Context
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.media.session.PlaybackState
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.bili.BiliAdapter
import com.shizuku.openflow.bili.BiliApi
import com.shizuku.openflow.bili.BiliLive
import com.shizuku.openflow.bili.BiliVideo
import com.shizuku.openflow.bili.SearchCandidate
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.model.PendingTakeover
import com.shizuku.openflow.net.StateClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 采集引擎：
 *   NLS 读 B 站 MediaSession → 锚点算进度 → 解析内容（视频/直播）→ 定时上报 → 执行远端命令。
 *
 * 三条内容来源（优先级从高到低）：
 *   1. MediaSession 的 metadata（视频最稳）
 *   2. B 站通知文本（切后台后出现，兜底）
 */
object CaptureEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _state = MutableStateFlow<FlowState?>(null)
    val state: StateFlow<FlowState?> = _state

    private val _candidates = MutableStateFlow<List<SearchCandidate>>(emptyList())
    val candidates: StateFlow<List<SearchCandidate>> = _candidates

    private val _pending = MutableStateFlow<List<PendingTakeover>>(emptyList())
    val pending: StateFlow<List<PendingTakeover>> = _pending

    private val _lastUpload = MutableStateFlow("未配置中转地址")
    val lastUpload: StateFlow<String> = _lastUpload

    private val _selfCheck = MutableStateFlow("未开始")
    val selfCheck: StateFlow<String> = _selfCheck

    private val _diagnostics = MutableStateFlow("")
    val diagnostics: StateFlow<String> = _diagnostics

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    private var seq = 0L
    private var lastUploadAt = 0L
    private var idleSamples = 0
    private var lastSampleAt = 0L

    /** 最近一次"直播内容"（会话/通知/读屏）上报的时间；这段时间内空状态不覆盖它 */
    @Volatile
    private var lastLiveAt = 0L

    /** 历史接口探测节流 */
    private var lastHistoryProbeAt = 0L

    private var lastLoggedPage: PageKind = PageKind.UNKNOWN

    /**
     * 直播房间租约：把「本机进入直播页的时刻」和账号观看历史里的一条记录配对，
     * 配对成功就在这次页面会话里固定使用它 —— 别的设备后进入把历史顶掉也不影响本机。
     */
    private data class LiveLease(
        val roomId: Long,
        val title: String?,
        val up: String?,
        /** 配对依据的进入时刻（PageStateProbe.lastResumeAt，0 表示没有使用情况权限） */
        val anchorAt: Long,
        val pairedAt: Long,
        val expiresAt: Long,
        /** strong = 进入窗口内直接配上；weak = 靠 UP/标题补配 */
        val strength: String,
    )

    private var liveLease: LiveLease? = null
    /** 上一次直播页的进入时刻，用来判断"是不是又进了新页面" */
    private var lastLiveAnchorAt = 0L
    /** 直播页上「已无播放」开始的时刻，持续 LEASE_IDLE_MS 就让租约失效 */
    private var liveIdleSince = 0L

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

    /** 历史接口最近一次命中的标题/UP（会话缺失时用来补展示） */
    private var lastHistoryTitle: String? = null
    private var lastHistoryUp: String? = null

    /** 上一次有内容的状态（metadata 被清空 / 直播没有会话时兜底） */
    private var lastContent: FlowState? = null
    /** lastContent 的更新时间：防止"通知一直挂着"时无限期沿用旧内容 */
    private var lastContentAt = 0L

    // 内容解析缓存：只有 mediaId / 标题+时长 变化时才重新解析
    private var resolvedKey: String? = null
    private var resolvedVideo: BiliVideo? = null
    private var resolvedLive: BiliLive? = null
    private var manualBvid: String? = null
    private var resolving = false

    private val registering = java.util.concurrent.atomic.AtomicBoolean(false)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun lastSampleAgeSec(): Long =
        if (lastSampleAt <= 0L) -1L else (System.currentTimeMillis() - lastSampleAt) / 1000L

    fun log(message: String) {
        val line = "${timeFormat.format(Date())} $message"
        _logs.value = (_logs.value + line).takeLast(200)
        android.util.Log.i("OpenFlow", message)
    }

    fun start(ctx: Context) {
        if (_running.value) return
        _running.value = true
        val app = ctx.applicationContext
        log("采集启动（采样 ${AppPrefs.sampleMs(app)} ms，上报 ${AppPrefs.uploadMs(app)} ms）")
        loopJob = scope.launch {
            while (_running.value) {
                try {
                    sampleOnce(app)
                } catch (t: Throwable) {
                    log("采样异常：${t.javaClass.simpleName} ${t.message}")
                }
                delay(AppPrefs.sampleMs(app).toLong().coerceAtLeast(500L))
            }
        }
    }

    fun stop() {
        if (!_running.value) return
        _running.value = false
        loopJob?.cancel()
        loopJob = null
        log("采集停止")
    }

    // ── 采样 ────────────────────────────────────────────────────────────

    private suspend fun sampleOnce(ctx: Context) {
        lastSampleAt = System.currentTimeMillis()
        val controller = PlaybackBridge.biliController()
        _selfCheck.value = if (controller == null) {
            "session=null（${PlaybackBridge.snapshot()}）"
        } else {
            BiliAdapter.selfCheck(controller)
        }

        // 页面类型判定（需要"使用情况访问"权限；没授权时恒为 UNKNOWN，退回旧逻辑）
        val (page, biliForeground) = PageStateProbe.snapshot(ctx)
        if (biliForeground && page != lastLoggedPage) {
            lastLoggedPage = page
            log("页面类型=${page}（B 站前台）")
        }
        if (biliForeground) {
            when (page) {
                PageKind.BROWSE -> {
                    // 浏览页：不发布内容
                    publishInactive(ctx)
                    return
                }
                PageKind.LIVE -> {
                    // 直播页：历史接口优先
                    publishLivePage(ctx, controller)
                    return
                }
                PageKind.VIDEO -> {
                    // 视频页：会话优先；没有会话才用历史兜底
                    if (controller == null) {
                        publishVideoFromHistory(ctx)
                        return
                    }
                }
                PageKind.UNKNOWN -> Unit
            }
        }

        if (controller == null) {
            idleSamples += 1
            // B 站的媒体通知还在 = 还"在场"：小窗 / 画中画 / 后台播放时活动页不再是 B 站，
            // 但通知一定还在。只有"没有会话 + 没有通知"才算真的退出。
            val notiAlive = biliNotificationAlive()
            if (idleSamples > 30 && !notiAlive) lastContent = null

            if (!biliForeground && !notiAlive) {
                // 没有前台判定权限时给 10 秒缓冲，避免权限缺失时直播刚开就被判空闲
                if (PageStateProbe.hasPermission(ctx) || idleSamples > 10) {
                    if (idleSamples % 15 == 1) {
                        val nls = if (PlaybackBridge.attached) "已连接" else "未连接"
                        log("未检测到 B 站会话/通知（通知监听 $nls；${PlaybackBridge.snapshot()}）")
                        if (!PlaybackBridge.attached) {
                            val ok = PlaybackBridge.rebind(ctx)
                            log(if (ok) "已请求重新绑定通知监听" else "重新绑定通知监听失败")
                        }
                    }
                    publishInactive(ctx)
                    return
                }
            }

            // 还在场但会话丢了（小窗/PiP 常见）：沿用上次内容续报，别让对端掉线。
            // 但只认 10 分钟内的内容，避免通知一直挂着把旧内容无限期上报。
            val cached = lastContent
            val cachedFresh = System.currentTimeMillis() - lastContentAt < 10 * 60_000L
            if (notiAlive && cachedFresh && cached != null && (cached.live || cached.bvid != null || cached.title != null)) {
                val playing = isMusicActive(ctx)
                val kept = cached.copy(
                    ts = System.currentTimeMillis() / 1000.0,
                    seq = ++seq,
                    active = playing,
                    playState = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                )
                _state.value = kept
                maybeUpload(ctx, kept)
                return
            }

            if (publishFromNotification(ctx)) return

            publishInactive(ctx)
            return
        }
        idleSamples = 0

        val st = controller.playbackState
        if (st == null) {
            publishInactive(ctx)
            return
        }

        val sessionPlaying = st.state == PlaybackState.STATE_PLAYING || st.state == PlaybackState.STATE_BUFFERING

        // B 站已不在前台、会话也不在播、通知也没了：这才是"退出播放"，报闲置。
        // 小窗/画中画时通知还在，不判闲置。没有「使用情况访问」权限时判断不了前台，
        // 保守沿用旧行为（继续报暂停态）。
        if (
            PageStateProbe.hasPermission(ctx) &&
            !biliForeground &&
            !sessionPlaying &&
            !biliNotificationAlive()
        ) {
            publishInactive(ctx)
            return
        }

        val md = controller.metadata
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val estMs = BiliAdapter.estimatePositionMs(st, nowElapsed)
        val mediaId = BiliAdapter.mediaId(md)
        val metaTitle = BiliAdapter.title(md)
            ?: if (md == null) PlaybackBridge.biliNotificationText() else null
        val durMs = BiliAdapter.durationMs(md)
        val key = resolveKey(md, mediaId, metaTitle, durMs)

        if (key != null && key != resolvedKey && !resolving) {
            resolveContent(ctx, md, mediaId, metaTitle, durMs, key)
        }

        val resolvedVideoNow = if (key != null && key == resolvedKey) resolvedVideo else null
        val resolvedLiveNow = if (key != null && key == resolvedKey) resolvedLive else null
        val liveMeta = BiliAdapter.isLiveMeta(md)
        val active = sessionPlaying

        if (liveMeta || resolvedLiveNow != null) {
            val live = resolvedLiveNow
            // 只认 B 站自己的声音，别把别的 App 在放歌当成本机在播
            val musicActive = playingNow(ctx, active)
            val nowSec = nowMs / 1000.0
            val titleHint = live?.title?.ifBlank { null }
                ?: specificTitle(BiliAdapter.roomTitle(md))
                ?: specificTitle(metaTitle)
            val upHint = live?.upName ?: specificUp(BiliAdapter.upName(md))
            // 会话里已经有房间号（UP/标题反查命中）就不用查历史；
            // 只有拿不到时才走租约（进入时刻配对 + 本页面内固定）
            val lease = if (live?.roomId == null) {
                ensureLiveLease(
                    ctx = ctx,
                    titleHint = titleHint,
                    upHint = upHint,
                    enterAt = PageStateProbe.lastResumeAt,
                    active = musicActive,
                )
            } else {
                null
            }
            val roomId = live?.roomId?.takeIf { it > 0L } ?: lease?.roomId
            val state = FlowState(
                deviceId = AppPrefs.deviceId(ctx),
                ts = nowSec,
                seq = ++seq,
                app = BiliAdapter.PKG,
                active = musicActive,
                playState = if (musicActive) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                positionMs = 0L,
                updatedMs = 0L,
                speed = 1f,
                title = titleHint ?: "直播",
                partName = upHint,
                durSec = 0L,
                confidence = when {
                    roomId == null -> "live-unresolved"
                    live?.roomId != null -> "live"
                    else -> "live-history"
                },
                seekable = false,
                live = true,
                roomId = roomId,
            )
            lastLiveAt = nowMs
            publish(ctx, state, cache = true)
            return
        }

        val p = BiliAdapter.trackNumber(md)
        val videoPage = resolvedVideoNow?.page(p)
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = nowMs / 1000.0,
            seq = ++seq,
            app = BiliAdapter.PKG,
            active = active,
            playState = st.state,
            positionMs = estMs,
            updatedMs = st.lastPositionUpdateTime,
            speed = st.playbackSpeed,
            title = metaTitle ?: resolvedVideoNow?.title,
            mediaId = mediaId,
            bvid = resolvedVideoNow?.bvid ?: manualBvid ?: BiliAdapter.bvidFromMediaId(mediaId),
            cid = videoPage?.cid ?: resolvedVideoNow?.cid,
            p = p,
            pageCount = resolvedVideoNow?.pageCount ?: 1,
            partName = videoPage?.part?.takeIf { it.isNotBlank() },
            durSec = when {
                durMs > 0 -> durMs / 1000
                videoPage != null -> videoPage.durationSec
                else -> resolvedVideoNow?.durationSec ?: 0L
            },
            confidence = when {
                manualBvid != null && key == resolvedKey -> "manual"
                resolvedVideoNow != null && mediaId != null -> "mediaId"
                resolvedVideoNow != null -> "search"
                !metaTitle.isNullOrBlank() -> "title-only"
                else -> "none"
            },
            seekable = BiliAdapter.canSeek(st),
        )

        var out = state
        if (out.title == null && out.bvid == null && out.mediaId == null) {
            val cached = lastContent
            if (cached != null) {
                out = out.copy(
                    title = cached.title,
                    mediaId = cached.mediaId,
                    bvid = cached.bvid,
                    cid = cached.cid,
                    p = cached.p,
                    pageCount = cached.pageCount,
                    partName = cached.partName,
                    durSec = cached.durSec,
                    confidence = cached.confidence,
                    live = cached.live,
                    roomId = cached.roomId,
                )
            }
        }
        publish(ctx, out, cache = true)
    }

    private fun publish(ctx: Context, state: FlowState, cache: Boolean) {
        if (cache && (state.title != null || state.bvid != null || state.live)) {
            lastContent = state
            lastContentAt = System.currentTimeMillis()
        }
        _state.value = state
        ioLaunch { maybeUpload(ctx, state) }
    }

    /**
     * 拿本机这次直播会话的房间号：已有租约就直接用，没有就尝试从观看历史里配对。
     *
     * 配对的判据是「本机进入时刻」和「历史条目的 view_at」，不是"最新一条"——
     * 两台设备播不同直播间时，先进入的那台已经在进入时配好并固定住，
     * 后进入那台把历史顶掉也影响不到它。
     */
    private suspend fun ensureLiveLease(
        ctx: Context,
        titleHint: String?,
        upHint: String?,
        enterAt: Long,
        active: Boolean,
    ): LiveLease? {
        val now = System.currentTimeMillis()

        // 又进了新的直播页（RESUMED 时刻往前走了）：旧租约作废，重新配
        if (enterAt > 0L && enterAt > lastLiveAnchorAt + 1500L) {
            if (liveLease != null) log("租约：进入新的直播页，旧房间 ${liveLease?.roomId} 作废")
            liveLease = null
            lastLiveAnchorAt = enterAt
            lastHistoryProbeAt = 0L
        }

        // 离开播放很久了：别拿旧租约继续骗人
        if (!active) {
            if (liveIdleSince == 0L) liveIdleSince = now
            val lease = liveLease
            if (lease != null && now - liveIdleSince >= leaseIdleMs) {
                log("租约：直播已停 ${(now - liveIdleSince) / 1000}s，房间 ${lease.roomId} 作废")
                liveLease = null
                lastHistoryProbeAt = 0L
            }
        } else {
            liveIdleSince = 0L
        }

        val current = liveLease
        if (current != null && leaseStillValid(current, now, titleHint, upHint)) {
            return current
        }
        if (current != null) {
            log("租约：房间 ${current.roomId} 与本机内容不符，作废重配")
            liveLease = null
            lastHistoryProbeAt = 0L
        }

        val paired = pairFromHistory(ctx, titleHint, upHint, enterAt, now) ?: return null
        liveLease = paired
        lastHistoryTitle = paired.title
        lastHistoryUp = paired.up ?: upHint
        log(
            "租约：room=${paired.roomId}《${paired.title ?: "-"}》up=${paired.up ?: "-"} " +
                "（${paired.strength}，anchor=${if (paired.anchorAt > 0) "${(now - paired.anchorAt) / 1000}s 前" else "无"}）"
        )
        return paired
    }

    /** 租约还有效吗：没过期，并且本机看到的标题/UP 没变 */
    private fun leaseStillValid(lease: LiveLease, now: Long, titleHint: String?, upHint: String?): Boolean {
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
     * 直播页 metadata 里的通用文案（"哔哩哔哩 · 正在直播中"）不能当房间标题用，
     * 否则会跟历史里拿到的真实房名对不上，把刚配好的租约反复判成"内容变了"。
     */
    private fun specificTitle(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.contains("正在直播") || text.contains("直播中")) return null
        if (text == "直播" || text == "哔哩哔哩") return null
        return text
    }

    private fun specificUp(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text == "哔哩哔哩" || text.contains("正在直播") || text.contains("直播中")) return null
        return text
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
        val cookie = com.shizuku.openflow.net.BiliAuth.cookie(ctx) ?: return null
        // 没配上的时候 45 秒才重试一次，别把历史接口打爆
        if (now - lastHistoryProbeAt < 45_000L) return null
        lastHistoryProbeAt = now

        val entry = com.shizuku.openflow.net.BiliHistory.latestLive(cookie) ?: run {
            log("租约：没读到直播历史（未登录 / 历史里没有直播）")
            return null
        }
        val entryAt = entry.viewAt * 1000L
        val deltaMs = if (enterAt > 0L && entryAt > 0L) kotlin.math.abs(entryAt - enterAt) else Long.MAX_VALUE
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

    private fun looselySame(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val x = a.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")
        val y = b.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")
        if (x.isEmpty() || y.isEmpty()) return false
        if (x.contains(y) || y.contains(x)) return true
        val common = x.filter { it in y }.length
        return common.toDouble() / maxOf(x.length, y.length) >= 0.6
    }

    /** 页面已确认是直播间：房间号走租约（进入时刻配对 + 本页面内固定） */
    private suspend fun publishLivePage(ctx: Context, controller: android.media.session.MediaController?) {
        val md = controller?.metadata
        // 通用标题（"哔哩哔哩 · 正在直播中"）当不了房名，过滤掉
        val title = specificTitle(BiliAdapter.title(md)) ?: specificTitle(BiliAdapter.roomTitle(md))
        val up = specificUp(BiliAdapter.upName(md))
        // 页面路径没有会话状态可依，只能看系统当前的音乐占用
        val musicActive = playingNow(ctx, null)

        val lease = ensureLiveLease(
            ctx = ctx,
            titleHint = title,
            upHint = up,
            enterAt = PageStateProbe.lastResumeAt,
            active = musicActive,
        )
        val room = lease?.roomId
        val recent = lastContent?.takeIf {
            it.live && System.currentTimeMillis() - lastLiveAt < 600_000L
        }
        val showTitle = title ?: lease?.title ?: lastHistoryTitle ?: recent?.title
        val showUp = up ?: lease?.up ?: lastHistoryUp ?: recent?.partName
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = BiliAdapter.PKG,
            active = musicActive,
            playState = if (musicActive) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 1f,
            title = showTitle ?: "直播",
            partName = showUp,
            durSec = 0L,
            confidence = if (room == null) "live-unresolved" else "live-history",
            seekable = false,
            live = true,
            roomId = room,
        )
        log("直播页：${state.title} room=${room ?: "-"}（${state.confidence}）")
        lastLiveAt = System.currentTimeMillis()
        publish(ctx, state, cache = true)
    }

    /** 页面已确认是视频，但拿不到 MediaSession：用历史兜底标题/进度 */
    private suspend fun publishVideoFromHistory(ctx: Context) {
        val cookie = com.shizuku.openflow.net.BiliAuth.cookie(ctx)
        val entry = if (cookie != null) {
            com.shizuku.openflow.net.BiliHistory.latestVideo(cookie)
        } else {
            null
        }
        if (entry == null) {
            publishInactive(ctx)
            return
        }
        val musicActive = playingNow(ctx, null)
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = BiliAdapter.PKG,
            active = musicActive,
            playState = if (musicActive) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = entry.progressSec * 1000,
            updatedMs = 0L,
            speed = 1f,
            title = entry.title,
            bvid = entry.bvid,
            partName = entry.author,
            durSec = entry.durationSec,
            confidence = "history",
            seekable = entry.durationSec > 0,
        )
        log("视频页（无会话）：${state.title} @${entry.progressSec}s / ${entry.durationSec}s")
        publish(ctx, state, cache = true)
    }

    private suspend fun publishInactive(ctx: Context) {
        // 先收拾状态再判重：退出播放时租约/计时必须立刻清掉，
        // 否则下一次采样还会拿着旧租约继续上报流转
        liveLease = null
        liveIdleSince = 0L
        lastLiveAt = 0L

        val current = _state.value
        if (current != null && !current.active && current.playState == 0) return
        val nowMs = System.currentTimeMillis()
        val inactive = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = nowMs / 1000.0,
            seq = ++seq,
            app = BiliAdapter.PKG,
            active = false,
            playState = 0,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 0f,
            confidence = "none",
        )
        _state.value = inactive
        _lastUpload.value = "无 B 站播放会话"
        maybeUpload(ctx, inactive)
    }

    /**
     * B 站的媒体通知还在不在。
     * 小窗 / 画中画 / 后台播放时，B 站活动页不再是"前台"，
     * 但媒体通知一定还在——用它判断"这台设备还在不在放"。
     */
    private fun biliNotificationAlive(): Boolean = PlaybackBridge.biliNotificationSnapshot() != null

    /**
     * 本机是不是在放 B 站的内容。
     *
     * 有会话状态就信会话（暂停就是暂停，别的 App 放歌也影响不到）；
     * 没有会话（直播页 / 通知兜底）才退回系统的音乐占用判断 —— 后者是全局的，
     * 但只在"B 站前台/通知在"的场景用，够用。
     * 拿不到音频状态时按"没在播"处理（fail-closed），不要凭空制造"播放中"。
     */
    private fun playingNow(ctx: Context, sessionActive: Boolean?): Boolean =
        sessionActive ?: isMusicActive(ctx)

    private fun isMusicActive(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.isMusicActive
    } catch (t: Throwable) {
        false
    }

    // ── 内容解析 ────────────────────────────────────────────────────────

    private fun resolveKey(
        md: android.media.MediaMetadata?,
        mediaId: String?,
        title: String?,
        durMs: Long,
    ): String? {
        if (BiliAdapter.isLiveMeta(md)) {
            return "live:${BiliAdapter.upName(md).orEmpty()}|${BiliAdapter.roomTitle(md).orEmpty()}"
        }
        return when {
            !mediaId.isNullOrBlank() -> "id:$mediaId"
            !title.isNullOrBlank() -> "t:$title|${durMs / 1000}"
            else -> null
        }
    }

    private fun resolveContent(
        ctx: Context,
        md: android.media.MediaMetadata?,
        mediaId: String?,
        title: String?,
        durMs: Long,
        key: String,
    ) {
        if (resolving) return
        resolving = true
        _diagnostics.value = BiliAdapter.dumpMetadata(md)
        _candidates.value = emptyList()
        manualBvid = null
        ioLaunch {
            try {
                resolvedVideo = null
                resolvedLive = null

                if (BiliAdapter.isLiveMeta(md)) {
                    val up = BiliAdapter.upName(md)
                    val roomTitle = BiliAdapter.roomTitle(md)
                    resolvedLive = resolveLiveRoom(up, listOfNotNull(roomTitle))
                    resolvedKey = key
                    log(
                        "直播解析：up=${up ?: "-"} 房名=${roomTitle ?: "-"} → " +
                            (resolvedLive?.let { "room=${it.roomId}《${it.title}》" } ?: "未定位房间号")
                    )
                    return@ioLaunch
                }

                // 0) mediaId 本身就是房间号
                BiliAdapter.liveRoomCandidate(mediaId)?.let { room ->
                    val live = BiliApi.liveInfo(room)
                    if (live != null) {
                        resolvedLive = live
                        resolvedKey = key
                        log("直播房间 ${live.roomId}《${live.title}》")
                        return@ioLaunch
                    }
                }

                // 1) 人工校正
                var video: BiliVideo? = null
                AppPrefs.overrideFor(ctx, key)?.let { bvid ->
                    manualBvid = bvid
                    video = BiliApi.viewByBvid(bvid)
                    log("使用人工校正 $bvid")
                }

                // 2) mediaId → aid（真机是 aid*10 + (P-1)）
                if (video == null) {
                    val durSec = durMs / 1000
                    for (aid in BiliAdapter.aidCandidates(mediaId)) {
                        val cand = BiliApi.viewByAid(aid) ?: continue
                        if (durSec > 0 && !cand.durationMatches(durSec, 3L)) continue
                        video = cand
                        break
                    }
                }

                // 3) mediaId 直接是 BV
                if (video == null) {
                    BiliAdapter.bvidFromMediaId(mediaId)?.let { bvid ->
                        video = BiliApi.viewByBvid(bvid)
                    }
                }

                // 4) 标题 + 时长搜索
                if (video == null && !title.isNullOrBlank()) {
                    val durSec = durMs / 1000
                    video = BiliApi.searchByTitle(title, durSec)
                    if (video == null) {
                        val cands = BiliApi.candidates(title, durSec)
                        _candidates.value = cands
                        if (cands.isNotEmpty()) {
                            log("搜索无精确命中，给出 ${cands.size} 个候选")
                        }
                    }
                }

                resolvedVideo = video
                resolvedKey = key
                if (video == null && !title.isNullOrBlank()) {
                    log("未定位到 BV，退化为标题展示：$title")
                }
            } catch (t: Throwable) {
                log("内容解析失败：${t.javaClass.simpleName} ${t.message}")
            } finally {
                resolving = false
            }
        }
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

    /** 通知兜底：B 站前台没 session 时，用通知文本推一条状态 */
    private suspend fun publishFromNotification(ctx: Context): Boolean {
        val (ntTitle, ntText) = PlaybackBridge.biliNotificationSnapshot() ?: return false
        val blob = listOfNotNull(ntTitle, ntText).joinToString(" ")
        if (blob.isBlank()) return false
        val looksLive = blob.contains("正在直播") || blob.contains("直播中")
        if (!looksLive) return false

        val up = ntTitle?.takeIf { it.isNotBlank() && !it.contains("直播") && it != "哔哩哔哩" }
        val roomTitle = ntText?.takeIf { it.isNotBlank() }
        val live = resolveLiveRoom(up, listOfNotNull(roomTitle))
        val musicActive = playingNow(ctx, null)
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = BiliAdapter.PKG,
            active = musicActive,
            playState = if (musicActive) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 1f,
            title = live?.title ?: roomTitle ?: ntTitle,
            partName = live?.upName ?: up,
            durSec = 0L,
            confidence = if (live != null) "live" else "notification-live",
            seekable = false,
            live = true,
            roomId = live?.roomId,
        )
        log("通知兜底：${state.title ?: "-"} room=${state.roomId ?: "-"}")
        lastLiveAt = System.currentTimeMillis()
        publish(ctx, state, cache = true)
        return true
    }

    /** 人工点选候选：记住 title|dur → bvid，立刻生效 */
    fun applyManual(ctx: Context, title: String?, durSec: Long, bvid: String) {
        val key = if (!title.isNullOrBlank()) "t:$title|$durSec" else null
        if (key != null) {
            AppPrefs.setOverride(ctx, key, bvid)
            log("人工校正已记住：$bvid")
        }
        manualBvid = bvid
        resolvedKey = null
    }

    // ── 上报 ────────────────────────────────────────────────────────────

    private suspend fun maybeUpload(ctx: Context, state: FlowState) {
        val base = AppPrefs.backendUrl(ctx)
        if (base.isBlank()) {
            _lastUpload.value = "未配置后端地址（仅本机可用）"
            return
        }
        val now = System.currentTimeMillis()
        // 进入闲置是"离开播放"的即时信号，别被上报节流压后（否则对端还会看到几分钟前的在播状态）
        val idle = !state.active && state.playState == 0
        if (!idle && now - lastUploadAt < AppPrefs.uploadMs(ctx)) return
        lastUploadAt = now

        if (AppPrefs.deviceToken(ctx).isBlank()) {
            ensureRegistered(ctx, base)
        }
        val token = AppPrefs.deviceToken(ctx)
        if (token.isBlank()) {
            _lastUpload.value = "未注册设备（去设置页注册）"
            return
        }

        val res = withContext(Dispatchers.IO) { StateClient.upload(base, token, state) }
        val stamp = timeFormat.format(Date())
        _lastUpload.value = when {
            !res.ok -> "上报失败 $stamp · ${res.error ?: "未知错误"}"
            !res.accepted -> "上报被丢弃（服务端有更新的状态）$stamp"
            else -> "上报成功 $stamp"
        }

        if (res.commands.isNotEmpty()) {
            res.commands.forEach { command ->
                if (command == "pause") {
                    PlaybackBridge.biliController()?.transportControls?.pause()
                    log("执行远端命令：pause")
                }
            }
        }
        if (res.pending.isNotEmpty()) {
            _pending.value = res.pending
        } else if (_pending.value.isNotEmpty()) {
            _pending.value = emptyList()
        }
    }

    private suspend fun ensureRegistered(ctx: Context, base: String) {
        if (!registering.compareAndSet(false, true)) return
        try {
            val deviceId = AppPrefs.deviceId(ctx)
            val model = Build.MODEL ?: "android"
            val reg = withContext(Dispatchers.IO) {
                StateClient.register(base, deviceId, model, model, AppPrefs.registerSecret(ctx))
            }
            if (reg != null) {
                AppPrefs.setDeviceToken(ctx, reg.token)
                log("设备注册成功：${reg.deviceId}")
            } else {
                log("设备注册失败（检查后端地址 / 注册口令）")
            }
        } finally {
            registering.set(false)
        }
    }

    /** 同意/拒绝公用设备的接管请求 */
    fun resolvePending(ctx: Context, item: PendingTakeover, approve: Boolean) {
        val app = ctx.applicationContext
        ioLaunch {
            val base = AppPrefs.backendUrl(app)
            val token = AppPrefs.deviceToken(app)
            if (base.isBlank() || token.isBlank()) {
                log("未配置后端，无法处理接管请求")
                return@ioLaunch
            }
            val ok = withContext(Dispatchers.IO) {
                if (approve) {
                    StateClient.approveTakeover(base, token, item.id)
                } else {
                    StateClient.rejectTakeover(base, token, item.id)
                }
            }
            val who = item.fromDeviceId.ifBlank { "未知设备" }
            log(
                if (ok && approve) "已同意 $who 的接续请求"
                else if (ok) "已拒绝 $who 的接续请求"
                else "处理 $who 的请求失败（可能已过期）"
            )
            _pending.value = _pending.value.filterNot { it.id == item.id }
        }
    }

    private fun ioLaunch(block: suspend () -> Unit) {
        scope.launch { block() }
    }
}