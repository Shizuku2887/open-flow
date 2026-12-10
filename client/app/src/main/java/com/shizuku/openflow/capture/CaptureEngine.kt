package com.shizuku.openflow.capture

import android.content.Context
import android.os.Build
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
import android.media.session.MediaController
import android.media.session.PlaybackState
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.model.PendingTakeover
import com.shizuku.openflow.net.StateClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 采集引擎（站点无关）：
 *   NLS 读播放会话 / 通知 → 锚点算进度 → 让 [CaptureSite] 解析内容 → 定时上报 → 执行远端命令。
 *
 * 这里只做"通用的事"：
 *   - 采样与上报节流、闲置判定、小窗/PiP 的续报、远端命令；
 *   - 组装 [FlowState] 里与站点无关的字段（设备、时间、序号、播放态、进度）。
 *
 * 站点特供的部分（包名、metadata 约定、内容 ID 解析、直播间房间号、观看历史）由 [CaptureSite] 提供，
 * 目前是 `bili/BiliCaptureSite`，在 `FlowService` 启动时注入。
 */
object CaptureEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null

    /** 当前使用的站点适配器；由 [start] 注入 */
    @Volatile
    private var site: CaptureSite? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _state = MutableStateFlow<FlowState?>(null)
    val state: StateFlow<FlowState?> = _state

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

    /** 最近一次"直播内容"上报的时间；这段时间内空状态不覆盖它 */
    @Volatile
    private var lastLiveAt = 0L

    private var lastLoggedPage: PageKind = PageKind.UNKNOWN

    /** 上一次有内容的状态（metadata 被清空 / 会话丢失时兜底） */
    private var lastContent: FlowState? = null
    /** lastContent 的更新时间：防止"通知一直挂着"时无限期沿用旧内容 */
    private var lastContentAt = 0L

    // 内容解析缓存：只有 key 变化时才让站点重新解析
    private var resolvedKey: String? = null
    private var resolvedContent: SiteContent? = null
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

    fun start(ctx: Context, captureSite: CaptureSite) {
        if (_running.value) return
        site = captureSite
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

    /** 人工校正后调用：丢掉当前解析结果，下一轮重新解析 */
    fun invalidateContent() {
        resolvedKey = null
        resolvedContent = null
    }

    // ── 采样 ────────────────────────────────────────────────────────────

    private suspend fun sampleOnce(ctx: Context) {
        val site = site ?: return
        lastSampleAt = System.currentTimeMillis()

        val controller = PlaybackBridge.controllerFor(site.packages)
        _selfCheck.value = if (controller == null) {
            "session=null（${PlaybackBridge.snapshot()}）"
        } else {
            site.selfCheck(controller)
        }

        // 页面类型判定（需要"使用情况访问"权限；没授权时恒为 UNKNOWN，退回旧逻辑）
        val (page, siteForeground) = PageStateProbe.snapshot(ctx, site.packages, site::classifyPage)
        if (siteForeground && page != lastLoggedPage) {
            lastLoggedPage = page
            log("页面类型=$page（站点在前台）")
        }
        if (siteForeground) {
            when (page) {
                PageKind.BROWSE -> {
                    // 浏览页：不发布内容
                    publishInactive(ctx, site)
                    return
                }
                PageKind.LIVE -> {
                    // 直播页：房间号靠站点自己的会话态（B 站是观看历史租约）
                    publishLivePage(ctx, site, controller)
                    return
                }
                PageKind.VIDEO -> {
                    // 视频页：会话优先；没有会话才用站点兜底（B 站读观看历史）
                    if (controller == null) {
                        publishVideoFallback(ctx, site)
                        return
                    }
                }
                PageKind.UNKNOWN -> Unit
            }
        }

        if (controller == null) {
            idleSamples += 1
            // 站点通知还在 = 还"在场"：小窗 / 画中画 / 后台播放时活动页不再是站点，
            // 但通知一定还在。只有"没有会话 + 没有通知"才算真的退出。
            val notiAlive = notificationAlive(site)
            if (idleSamples > 30 && !notiAlive) lastContent = null

            if (!siteForeground && !notiAlive) {
                // 没有前台判定权限时给 10 秒缓冲，避免权限缺失时直播刚开就被判空闲
                if (PageStateProbe.hasPermission(ctx) || idleSamples > 10) {
                    if (idleSamples % 15 == 1) {
                        val nls = if (PlaybackBridge.attached) "已连接" else "未连接"
                        log("未检测到播放会话/通知（通知监听 $nls；${PlaybackBridge.snapshot()}）")
                        if (!PlaybackBridge.attached) {
                            val ok = PlaybackBridge.rebind(ctx)
                            log(if (ok) "已请求重新绑定通知监听" else "重新绑定通知监听失败")
                        }
                    }
                    publishInactive(ctx, site)
                    return
                }
            }

            // 还在场但会话丢了（小窗/PiP 常见）：沿用上次内容续报，别让对端掉线。
            // 但只认 10 分钟内的内容，避免通知一直挂着把旧内容无限期上报。
            val cached = lastContent
            val cachedFresh = System.currentTimeMillis() - lastContentAt < 10 * 60_000L
            if (notiAlive && cachedFresh && cached != null &&
                (cached.live || cached.bvid != null || cached.title != null)
            ) {
                val playing = AudioProbe.isMusicActive(ctx)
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

            if (publishFromNotification(ctx, site)) return

            publishInactive(ctx, site)
            return
        }
        idleSamples = 0

        val st = controller.playbackState
        if (st == null) {
            publishInactive(ctx, site)
            return
        }

        val sessionPlaying =
            st.state == PlaybackState.STATE_PLAYING || st.state == PlaybackState.STATE_BUFFERING

        // 站点已不在前台、会话也不在播、通知也没了：这才是"退出播放"，报闲置。
        // 小窗/画中画时通知还在，不判闲置。没有「使用情况访问」权限时判断不了前台，
        // 保守沿用旧行为（继续报暂停态）。
        if (PageStateProbe.hasPermission(ctx) &&
            !siteForeground &&
            !sessionPlaying &&
            !notificationAlive(site)
        ) {
            publishInactive(ctx, site)
            return
        }

        val nowMs = System.currentTimeMillis()
        val facts = MediaFacts.snapshot(controller)
            ?: run {
                publishInactive(ctx, site)
                return
            }
        val md = controller.metadata
        val metaTitle = facts.title
            ?: if (md == null) PlaybackBridge.notificationText(site.packages) else null
        val key = site.contentKey(md, facts, metaTitle)

        if (key != null && key != resolvedKey && !resolving) {
            resolveContent(ctx, site, md, facts, metaTitle, key)
        }

        val content = if (key != null && key == resolvedKey) resolvedContent else null
        val hints = site.liveHints(md)
        val liveNow = hints != null || content?.live == true

        if (liveNow) {
            // 只认自己的声音，别把别的 App 在放歌当成本机在播
            val active = playingNow(ctx, sessionPlaying)
            val merged = site.liveContent(ctx, md, content, active)
            val roomId = merged.roomId?.takeIf { it > 0L }
            val state = FlowState(
                deviceId = AppPrefs.deviceId(ctx),
                ts = nowMs / 1000.0,
                seq = ++seq,
                app = site.packages.first(),
                active = active,
                playState = if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                positionMs = 0L,
                updatedMs = 0L,
                speed = 1f,
                title = merged.title ?: hints?.title ?: "直播",
                partName = merged.upName ?: hints?.upName,
                durSec = 0L,
                confidence = when {
                    roomId == null -> "live-unresolved"
                    content?.roomId != null -> "live"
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

        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = nowMs / 1000.0,
            seq = ++seq,
            app = site.packages.first(),
            active = sessionPlaying,
            playState = facts.playState,
            positionMs = facts.positionMs,
            updatedMs = facts.updatedMs,
            speed = facts.speed,
            title = metaTitle ?: content?.title,
            mediaId = facts.mediaId,
            bvid = content?.bvid ?: site.manualBvid ?: site.fallbackBvid(md),
            cid = content?.cid,
            p = facts.track,
            pageCount = content?.pageCount ?: 1,
            partName = content?.partName?.takeIf { it.isNotBlank() },
            durSec = when {
                facts.durMs > 0 -> facts.durMs / 1000
                content != null -> content.durSec
                else -> 0L
            },
            confidence = when {
                content != null && site.manualBvid != null -> "manual"
                content != null && facts.mediaId != null -> "mediaId"
                content != null -> "search"
                !metaTitle.isNullOrBlank() -> "title-only"
                else -> "none"
            },
            seekable = facts.seekable,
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

    /** 页面已确认是直播页：内容交给站点（B 站走观看历史租约） */
    private suspend fun publishLivePage(
        ctx: Context,
        site: CaptureSite,
        controller: MediaController?,
    ) {
        val md = controller?.metadata
        // 页面路径没有会话状态可依，只能看系统当前的音乐占用
        val active = playingNow(ctx, null)
        val content = site.resolveLivePage(ctx, md, PageStateProbe.lastResumeAt, active)
        val recent = lastContent?.takeIf {
            it.live && System.currentTimeMillis() - lastLiveAt < 600_000L
        }
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = site.packages.first(),
            active = active,
            playState = if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 1f,
            title = content?.title ?: recent?.title ?: "直播",
            partName = content?.upName ?: recent?.partName,
            durSec = 0L,
            confidence = if (content?.roomId == null) "live-unresolved" else "live-history",
            seekable = false,
            live = true,
            roomId = content?.roomId,
        )
        log("直播页：${state.title} room=${state.roomId ?: "-"}（${state.confidence}）")
        lastLiveAt = System.currentTimeMillis()
        publish(ctx, state, cache = true)
    }

    /** 页面已确认是视频但拿不到会话：交给站点兜底（B 站读观看历史） */
    private suspend fun publishVideoFallback(ctx: Context, site: CaptureSite) {
        val content = site.resolveVideoPage(ctx)
        if (content == null) {
            publishInactive(ctx, site)
            return
        }
        val active = playingNow(ctx, null)
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = site.packages.first(),
            active = active,
            playState = if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = content.positionMs ?: 0L,
            updatedMs = 0L,
            speed = 1f,
            title = content.title,
            bvid = content.bvid,
            partName = content.upName,
            durSec = content.durSec,
            confidence = "history",
            seekable = content.seekable ?: (content.durSec > 0),
        )
        log("视频页（无会话）：${state.title} @${state.positionMs / 1000}s / ${state.durSec}s")
        publish(ctx, state, cache = true)
    }

    private suspend fun publishInactive(ctx: Context, site: CaptureSite) {
        // 先收拾状态再判重：退出播放时站点会话态/计时必须立刻清掉，
        // 否则下一次采样还会拿着旧租约继续上报流转
        site.onLeavePlayback()
        lastLiveAt = 0L

        val current = _state.value
        if (current != null && !current.active && current.playState == 0) return
        val nowMs = System.currentTimeMillis()
        val inactive = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = nowMs / 1000.0,
            seq = ++seq,
            app = site.packages.first(),
            active = false,
            playState = 0,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 0f,
            confidence = "none",
        )
        _state.value = inactive
        _lastUpload.value = "无播放会话"
        maybeUpload(ctx, inactive)
    }

    /** 站点的媒体通知还在不在（小窗 / 画中画 / 后台播放时靠它判断"还在场"） */
    private fun notificationAlive(site: CaptureSite): Boolean =
        PlaybackBridge.notificationFor(site.packages) != null

    /**
     * 本机是不是在放站点的内容。
     *
     * 有会话状态就信会话（暂停就是暂停，别的 App 放歌也影响不到）；
     * 没有会话（直播页 / 通知兜底）才退回系统的音乐占用判断 —— 后者是全局的，
     * 但只在"站点前台/通知在"的场景用，够用。
     */
    private fun playingNow(ctx: Context, sessionActive: Boolean?): Boolean =
        sessionActive ?: AudioProbe.isMusicActive(ctx)

    // ── 内容解析 ────────────────────────────────────────────────────────

    private fun resolveContent(
        ctx: Context,
        site: CaptureSite,
        md: android.media.MediaMetadata?,
        facts: MediaFacts.Snapshot,
        title: String?,
        key: String,
    ) {
        if (resolving) return
        resolving = true
        _diagnostics.value = MediaFacts.dump(md)
        ioLaunch {
            try {
                resolvedContent = site.resolveContent(ctx, md, facts, title)
                resolvedKey = key
            } catch (t: Throwable) {
                log("内容解析失败：${t.javaClass.simpleName} ${t.message}")
            } finally {
                resolving = false
            }
        }
    }

    /** 通知兜底：站点用通知文本推一条状态 */
    private suspend fun publishFromNotification(ctx: Context, site: CaptureSite): Boolean {
        val (ntTitle, ntText) = PlaybackBridge.notificationFor(site.packages) ?: return false
        val content = site.resolveFromNotification(ctx, ntTitle, ntText) ?: return false
        val active = playingNow(ctx, null)
        val state = FlowState(
            deviceId = AppPrefs.deviceId(ctx),
            ts = System.currentTimeMillis() / 1000.0,
            seq = ++seq,
            app = site.packages.first(),
            active = active,
            playState = if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            positionMs = 0L,
            updatedMs = 0L,
            speed = 1f,
            title = content.title,
            partName = content.upName,
            durSec = 0L,
            confidence = if (content.roomId != null) "live" else "notification-live",
            seekable = false,
            live = true,
            roomId = content.roomId,
        )
        log("通知兜底：${state.title ?: "-"} room=${state.roomId ?: "-"}")
        lastLiveAt = System.currentTimeMillis()
        publish(ctx, state, cache = true)
        return true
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
                    pausePlayback()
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

    /** 远端命令：让当前会话暂停（不关心是哪家 App，会话就是通用入口） */
    private fun pausePlayback() {
        val site = site ?: return
        PlaybackBridge.controllerFor(site.packages)?.transportControls?.pause()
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