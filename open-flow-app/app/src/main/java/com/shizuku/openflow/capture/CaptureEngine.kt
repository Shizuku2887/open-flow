package com.shizuku.openflow.capture

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.mutableStateListOf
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

    /** 本页面最近一次解析到的直播间（历史接口只在 45s 节流里查一次，之后沿用） */
    private var lastLiveRoomId: Long? = null
    private var lastLiveRoomAt = 0L

    /** 历史接口最近一次命中的标题/UP（会话缺失时用来补展示） */
    private var lastHistoryTitle: String? = null
    private var lastHistoryUp: String? = null

    /** 上一次有内容的状态（metadata 被清空 / 直播没有会话时兜底） */
    private var lastContent: FlowState? = null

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
            val liveRecent = System.currentTimeMillis() - lastLiveAt < 120_000L
            if (idleSamples > 30 && !liveRecent) lastContent = null

            if (publishFromNotification(ctx)) return

            val cached = lastContent
            if (liveRecent && cached != null && cached.live) {
                val musicActive = isMusicActive(ctx)
                val kept = cached.copy(
                    ts = System.currentTimeMillis() / 1000.0,
                    seq = ++seq,
                    active = musicActive,
                    playState = if (musicActive) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                )
                _state.value = kept
                maybeUpload(ctx, kept)
                return
            }

            if (idleSamples % 15 == 1) {
                val nls = if (PlaybackBridge.attached) "已连接" else "未连接"
                log("未检测到 B 站会话（通知监听 $nls；${PlaybackBridge.snapshot()}）")
                if (!PlaybackBridge.attached) {
                    val ok = PlaybackBridge.rebind(ctx)
                    log(if (ok) "已请求重新绑定通知监听" else "重新绑定通知监听失败")
                }
            }
            publishInactive(ctx)
            return
        }
        idleSamples = 0

        val st = controller.playbackState
        if (st == null) {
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
        val active = st.state == PlaybackState.STATE_PLAYING || st.state == PlaybackState.STATE_BUFFERING

        if (liveMeta || resolvedLiveNow != null) {
            val live = resolvedLiveNow
            val musicActive = active || isMusicActive(ctx)
            val nowSec = nowMs / 1000.0
            val titleHint = live?.title?.ifBlank { null }
                ?: BiliAdapter.roomTitle(md)
                ?: metaTitle
            val upHint = live?.upName ?: BiliAdapter.upName(md)
            // 房间号未知时，用 B 站"观看历史"补（需要登录态，见设置页）
            val roomId = live?.roomId?.takeIf { it > 0L }
                ?: probeHistoryRoom(ctx, titleHint, upHint)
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
        val out = if (state.lanIp == null) state.copy(lanIp = currentLanIp(ctx)) else state
        if (cache && (out.title != null || out.bvid != null || out.live)) {
            lastContent = out
        }
        _state.value = out
        ioLaunch { maybeUpload(ctx, out) }
    }

    @Volatile
    private var cachedIp: String? = null

    @Volatile
    private var cachedIpAt = 0L

    /** 本机内网 IP（路由器抓包提示按 IP 对齐设备）；缓存 60s */
    private fun currentLanIp(ctx: Context): String? {
        val now = System.currentTimeMillis()
        cachedIp?.let { if (now - cachedIpAt < 60_000L) return it }
        var ip: String? = null
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val raw = wm.connectionInfo?.ipAddress ?: 0
            if (raw != 0) {
                ip = String.format(
                    "%d.%d.%d.%d",
                    raw and 0xff,
                    (raw shr 8) and 0xff,
                    (raw shr 16) and 0xff,
                    (raw shr 24) and 0xff,
                )
            }
        } catch (t: Throwable) {
            // 忽略，走下面的兜底
        }
        if (ip == null || ip == "0.0.0.0") {
            ip = try {
                java.net.NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<java.net.Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress }
                    ?.hostAddress
            } catch (t: Throwable) {
                null
            }
        }
        cachedIp = ip
        cachedIpAt = now
        return ip
    }

    /**
     * 用 B 站观看历史补房间号（需要用户扫码登录，cookie 加密存在本机）。
     * 只有"本机确实在放直播、且房间号未知"时才会调用；45 秒最多一次。
     */
    private suspend fun probeHistoryRoom(
        ctx: Context,
        titleHint: String?,
        upHint: String?,
        force: Boolean = false,
    ): Long? {
        val cookie = com.shizuku.openflow.net.BiliAuth.cookie(ctx) ?: return null
        val now = System.currentTimeMillis()
        if (!force && now - lastHistoryProbeAt < 45_000L) return null
        lastHistoryProbeAt = now

        val entry = com.shizuku.openflow.net.BiliHistory.latestLive(cookie) ?: run {
            log("历史接口：没读到直播记录（可能未登录、或历史里没有直播）")
            return null
        }
        // 交叉校验：标题相近，或 UP 名一致；完全没有本地线索时，只接受"刚刚打开"的记录
        val titleOk = !titleHint.isNullOrBlank() && looselySame(titleHint, entry.title)
        val upOk = !upHint.isNullOrBlank() && entry.upName != null && looselySame(upHint, entry.upName)
        val noHint = titleHint.isNullOrBlank() && upHint.isNullOrBlank()
        val fresh = System.currentTimeMillis() / 1000 - entry.viewAt <= 120L
        if (!titleOk && !upOk && !(noHint && fresh)) {
            log("历史接口：最新是《${entry.title}》（${entry.viewAt}s 前），与本机不符，忽略")
            return null
        }
        AppPrefs.saveRoom(ctx, entry.upName ?: upHint, entry.title, entry.roomId)
        lastHistoryTitle = entry.title
        lastHistoryUp = entry.upName ?: upHint
        log("历史接口：room=${entry.roomId}《${entry.title}》up=${entry.upName ?: "-"}")
        return entry.roomId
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

    /** 页面已确认是直播间：历史接口优先拿房间号，其次本地记忆 */
    private suspend fun publishLivePage(ctx: Context, controller: android.media.session.MediaController?) {
        val md = controller?.metadata
        val title = BiliAdapter.title(md)?.takeIf { it.isNotBlank() }
            ?: BiliAdapter.roomTitle(md)?.takeIf { it.isNotBlank() }
        val up = BiliAdapter.upName(md)

        // 进了新的直播间页面：丢掉旧缓存，强制重查历史
        val enterAt = PageStateProbe.lastResumeAt
        val newPage = enterAt > lastLiveRoomAt + 1500L
        if (newPage) lastLiveRoomId = null

        val historyRoom = probeHistoryRoom(ctx, title, up, force = newPage)
        val memoRoom = if (historyRoom == null) {
            AppPrefs.savedRoomByTitle(ctx, title) ?: AppPrefs.savedRoomByUp(ctx, up)
        } else {
            null
        }
        // 本页面之前已经解析出来的房间号（历史接口 45s 才查一次，中间沿用）
        val recentRoom = lastLiveRoomId
            ?.takeIf { System.currentTimeMillis() - lastLiveRoomAt < 600_000L }
        val room = historyRoom ?: memoRoom ?: recentRoom
        val recent = lastContent?.takeIf {
            it.live && System.currentTimeMillis() - lastLiveAt < 600_000L
        }
        val showTitle = title ?: lastHistoryTitle ?: recent?.title
        val showUp = up ?: lastHistoryUp ?: recent?.partName
        val musicActive = isMusicActive(ctx)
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
            confidence = when {
                room == null -> "live-unresolved"
                historyRoom != null -> "live-history"
                else -> "live-memo"
            },
            seekable = false,
            live = true,
            roomId = room,
        )
        log("直播页：${state.title} room=${room ?: "-"}（${state.confidence}）")
        if (room != null) {
            lastLiveRoomId = room
            lastLiveRoomAt = System.currentTimeMillis()
        }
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
        val musicActive = isMusicActive(ctx)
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
        lastLiveRoomId = null
        _lastUpload.value = "无 B 站播放会话"
        maybeUpload(ctx, inactive)
    }

    private fun isMusicActive(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.isMusicActive
    } catch (t: Throwable) {
        true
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
                    resolvedLive = resolveLiveRoom(ctx, up, listOfNotNull(roomTitle))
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
     * 直播间解析链：本地记忆 → 正在直播搜索 → UP 名查询。
     * 命中后写回记忆，(UP, 标题) → room_id，下次读不到标题也能直接打开。
     */
    private suspend fun resolveLiveRoom(ctx: Context, up: String?, titles: List<String>): BiliLive? {
        val generics = setOf(
            "推荐", "热门", "发现", "关注", "搜索", "我的", "分区", "娱乐", "游戏",
            "直播", "全部", "排行榜", "活动", "首页", "更多",
        )
        val safeTitles = titles.filter { it.length >= 3 && it !in generics }
        AppPrefs.savedRoomByUp(ctx, up)?.let { saved ->
            log("直播记忆：up=$up → room=$saved")
            return BiliApi.liveInfo(saved) ?: BiliLive(saved, safeTitles.firstOrNull() ?: "直播间 $saved", up, null, 0, 0)
        }
        for (t in safeTitles.take(3)) {
            AppPrefs.savedRoomByTitle(ctx, t)?.let { saved ->
                log("直播记忆：标题=$t → room=$saved")
                return BiliApi.liveInfo(saved) ?: BiliLive(saved, t, up, null, 0, 0)
            }
        }
        for (t in safeTitles.take(3)) {
            val found = BiliApi.findLiveRoom(up, t)
            if (found != null) {
                AppPrefs.saveRoom(ctx, up, t, found.roomId)
                return found
            }
        }
        if (up != null) {
            val byUp = BiliApi.roomByUname(up)
            if (byUp != null) {
                AppPrefs.saveRoom(ctx, up, safeTitles.firstOrNull(), byUp.roomId)
            }
            return byUp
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
        val live = resolveLiveRoom(ctx, up, listOfNotNull(roomTitle))
        val musicActive = isMusicActive(ctx)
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
        if (now - lastUploadAt < AppPrefs.uploadMs(ctx)) return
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