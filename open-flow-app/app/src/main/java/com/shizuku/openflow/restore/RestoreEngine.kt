package com.shizuku.openflow.restore

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.bili.BiliAdapter
import com.shizuku.openflow.bili.BiliApi
import com.shizuku.openflow.capture.PlaybackBridge
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.net.StateClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 复现引擎：deeplink 定位内容 → 等 session 就绪 → seekTo 精确落点 → play → ack。
 *
 * 关键依据：B 站 session 的 actions 里带 ACTION_SEEK_TO（实测 0x34F），
 * 因此不赌 deeplink 的 ?t= 参数，靠 TransportControls 落点。
 */
object RestoreEngine {
    private val _status = MutableStateFlow("待命")
    val status: StateFlow<String> = _status

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /**
     * 应用级作用域：接管要等 B 站起 session（最长 20s），期间界面可能被切走/重建。
     * 挂在组合作用域上会被取消（桌面小组件点进来就是这种情况），所以这里不受界面生命周期影响。
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 在应用级作用域里跑一次接管，调用方不用等结果。 */
    fun takeOverAsync(ctx: Context, state: FlowState) {
        appScope.launch {
            try {
                takeOver(ctx.applicationContext, state)
            } catch (t: Throwable) {
                _busy.value = false
                _status.value = "接管失败：${t.message ?: t.javaClass.simpleName}"
                CaptureEngine.log("接管失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun isBiliInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getLaunchIntentForPackage(BiliAdapter.PKG) != null
    } catch (t: Throwable) {
        false
    }

    fun webUrl(bvid: String, p: Int, sec: Long): String =
        "https://www.bilibili.com/video/$bvid?p=${p.coerceAtLeast(1)}&t=${sec.coerceAtLeast(0)}"

    fun appUrl(bvid: String, p: Int): String =
        "bilibili://video/$bvid?p=${p.coerceAtLeast(1)}"

    /** 只打开不落点（deeplink 的 ?t= 实测不可靠，落点交给 seekTo）。 */
    fun openContent(ctx: Context, bvid: String, p: Int): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(appUrl(bvid, p)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (t: ActivityNotFoundException) {
        false
    } catch (t: Throwable) {
        false
    }

    fun openWeb(ctx: Context, bvid: String, p: Int, sec: Long) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(webUrl(bvid, p, sec)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            _status.value = "打开浏览器失败：${t.message}"
        }
    }

    fun liveUrl(roomId: Long): String = "https://live.bilibili.com/$roomId"

    fun liveAppUrl(roomId: Long): String = "bilibili://live/$roomId"

    /**
     * 打开直播间：B 站不同版本吃的 scheme 不一样，逐个试。
     * 全部失败时由调用方退到浏览器。
     */
    fun openLiveRoom(ctx: Context, roomId: Long): Boolean {
        val candidates = listOf(
            "bilibili://live/$roomId",
            "bilibili://live.bilibili.com/$roomId",
        )
        for (uri in candidates) {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                CaptureEngine.log("打开直播间：$uri")
                return true
            } catch (t: Throwable) {
                // 换下一个 scheme
            }
        }
        return false
    }

    fun openLiveWeb(ctx: Context, roomId: Long) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(liveUrl(roomId)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            _status.value = "打开浏览器失败：${t.message}"
        }
    }

    /**
     * 完整接管。返回可读的结果字符串，同时写入 status。
     */
    suspend fun takeOver(ctx: Context, state: FlowState): String {
        if (_busy.value) return "正在接管中，忽略重复点击"
        _busy.value = true
        _status.value = "接管中…"
        try {
            if (state.live) return takeOverLive(ctx, state)

            val bvid = resolveBvid(state)
                ?: return fail("无法定位内容：没有 BV 也没有可用的 mediaId/标题")
            val p = state.p.coerceAtLeast(1)
            val posSec = state.positionSecAt()
            CaptureEngine.log("接管 ${state.deviceId}: $bvid P$p @ ${posSec.toLong()}s")

            if (!isBiliInstalled(ctx)) {
                openWeb(ctx, bvid, p, posSec.toLong())
                return fail("本机未安装 B 站，已用浏览器带 t 打开（进度 ${posSec.toLong()}s）")
            }

            // 1. 打开内容（不带 t）
            if (!openContent(ctx, bvid, p)) {
                openWeb(ctx, bvid, p, posSec.toLong())
                return fail("deeplink 无接收方，已退化到浏览器打开")
            }

            // 2. 等 session 就绪，最多 20 秒
            val ready = waitForSession(bvid, 20_000)
            if (!ready) {
                openWeb(ctx, bvid, p, posSec.toLong())
                return fail("20 秒内没等到可控制的播放会话（可能在放广告或未登录），已用浏览器兜底")
            }

            // 3. seekTo + play
            val controller = PlaybackBridge.biliController()
                ?: return fail("会话在 seek 前消失")
            val st = controller.playbackState
            if (!BiliAdapter.canSeek(st)) {
                return fail("当前会话不支持 ACTION_SEEK_TO，请手动拖到 ${posSec.toLong()}s")
            }
            val targetMs = (posSec * 1000).toLong().coerceAtLeast(0L)
            controller.transportControls.seekTo(targetMs)
            delay(600)
            controller.transportControls.play()

            // 4. 回落校验（误差超过 5 秒就报告，仍然算成功打开）
            delay(1200)
            val after = controller.playbackState
            val landed = after?.let {
                BiliAdapter.estimatePositionMs(it, SystemClock.elapsedRealtime())
            } ?: -1L
            val drift = if (landed >= 0) abs(landed - targetMs) / 1000.0 else -1.0

            // 5. 通知后端：普通设备 → 直接让源端暂停；公用设备 → 转成待确认
            val base = AppPrefs.backendUrl(ctx)
            var notice = ""
            if (base.isNotBlank()) {
                val outcome = withContext(Dispatchers.IO) {
                    StateClient.takeover(
                        base = base,
                        token = AppPrefs.deviceToken(ctx),
                        bvid = bvid,
                        roomId = null,
                        fromDeviceId = AppPrefs.deviceId(ctx),
                    )
                }
                notice = when {
                    !outcome.ok -> "接管声明失败：${outcome.message}"
                    outcome.pending -> "已请求对方确认（公用设备），对方同意后才会暂停"
                    else -> "已通知源端暂停"
                }
                CaptureEngine.log(notice)
            }

            val baseMsg = if (drift >= 0 && drift <= 5) {
                "接管成功：$bvid P$p @ ${targetMs / 1000}s（落点误差 ${"%.1f".format(drift)}s）"
            } else if (drift > 5) {
                "已 seek，但落点偏差 ${"%.1f".format(drift)}s（B 站可能忽略了本次 seek，可再点一次）"
            } else {
                "已发出 seek，暂时读不到落点（请看一眼画面）"
            }
            val msg = if (notice.isBlank()) baseMsg else "$baseMsg · $notice"
            _status.value = msg
            CaptureEngine.log(msg)
            return msg
        } catch (t: Throwable) {
            return fail("接管失败：${t.javaClass.simpleName} ${t.message}")
        } finally {
            _busy.value = false
        }
    }

    /** 直播：只能打开直播间，直播没有可迁移的进度。 */
    private suspend fun takeOverLive(ctx: Context, state: FlowState): String {
        val roomId = state.roomId ?: return fail("直播缺少房间号，先用「输入房间号」接管")
        CaptureEngine.log("接管直播 ${state.deviceId}: room=$roomId")
        return runLive(ctx, roomId)
    }

    /** 房间号反查失败时，由用户手输后接管（也用于直接指定直播间）。 */
    suspend fun takeOverLiveRoom(ctx: Context, roomId: Long): String {
        if (_busy.value) return "正在接管中，忽略重复点击"
        if (roomId <= 0L) return "房间号不合法"
        _busy.value = true
        _status.value = "接管中…"
        return try {
            CaptureEngine.log("接管直播（手动）: room=$roomId")
            runLive(ctx, roomId)
        } finally {
            _busy.value = false
        }
    }

    private suspend fun runLive(ctx: Context, roomId: Long): String {
        val webUrl = liveUrl(roomId)

        if (!isBiliInstalled(ctx)) {
            openLiveWeb(ctx, roomId)
            copyToClipboard(ctx, webUrl)
            return fail("本机未安装 B 站，已用浏览器打开直播间（链接已复制）")
        }

        // 1) 先试 B 站 deeplink；打不开或没进直播间就换下一个
        for (uri in listOf("bilibili://live/$roomId", "bilibili://live.bilibili.com/$roomId")) {
            if (!openUri(ctx, uri)) {
                CaptureEngine.log("没有 App 接收 $uri")
                continue
            }
            CaptureEngine.log("尝试打开 $uri")
            if (waitForLiveSession(15_000)) {
                PlaybackBridge.biliController()?.transportControls?.play()
                return finishLive(ctx, roomId)
            }
            CaptureEngine.log("$uri 打开后 15 秒内没进入直播间")
        }

        // 2) 网页链接：B 站若声明了 App Links 会直接进 App，否则进浏览器
        if (openUri(ctx, webUrl)) {
            CaptureEngine.log("尝试打开 $webUrl")
            if (waitForLiveSession(8_000)) {
                PlaybackBridge.biliController()?.transportControls?.play()
                return finishLive(ctx, roomId)
            }
        }

        // 3) 全都不行：把链接放到剪贴板，明确告诉用户
        copyToClipboard(ctx, webUrl)
        return fail("没能在这台设备上打开直播间（deeplink 与网页都试过了）。链接 $webUrl 已复制，可粘贴到浏览器打开")
    }

    private suspend fun finishLive(ctx: Context, roomId: Long): String {
        var notice = ""
        val base = AppPrefs.backendUrl(ctx)
        if (base.isNotBlank()) {
            val outcome = withContext(Dispatchers.IO) {
                StateClient.takeover(
                    base = base,
                    token = AppPrefs.deviceToken(ctx),
                    bvid = null,
                    roomId = roomId,
                    fromDeviceId = AppPrefs.deviceId(ctx),
                )
            }
            notice = when {
                !outcome.ok -> "接管声明失败：${outcome.message}"
                outcome.pending -> "已请求对方确认"
                else -> "已通知源端暂停"
            }
        }
        val msg = "已打开直播间 $roomId（直播没有进度可迁移）" +
            if (notice.isBlank()) "" else " · $notice"
        _status.value = msg
        CaptureEngine.log(msg)
        return msg
    }

    /**
     * 直接 startActivity，不依赖 resolveActivity：
     * Android 11+ 的包可见性会让 resolveActivity 在没声明 queries 时返回 null，
     * 之前用它做门禁会导致「明明有浏览器却判定打不开」。
     */
    private fun openUri(ctx: Context, uri: String): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (t: ActivityNotFoundException) {
        false
    } catch (t: Throwable) {
        false
    }

    private fun copyToClipboard(ctx: Context, text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("openflow", text))
        } catch (t: Throwable) {
            // 忽略
        }
    }

    /** 等 B 站进入直播态（标题含「正在直播」或封面在 /bfs/live/） */
    private suspend fun waitForLiveSession(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val controller = PlaybackBridge.biliController()
            if (controller != null) {
                val md = controller.metadata
                if (BiliAdapter.isLiveMeta(md)) {
                    CaptureEngine.log("直播间已就绪：${BiliAdapter.title(md) ?: "-"}")
                    return true
                }
            }
            delay(400)
        }
        return false
    }

    private suspend fun resolveBvid(state: FlowState): String? {
        state.bvid?.takeIf { it.isNotBlank() }?.let { return it }
        val aid = BiliAdapter.aidFromMediaId(state.mediaId)
        if (aid != null) {
            BiliApi.viewByAid(aid)?.let { return it.bvid }
        }
        BiliAdapter.bvidFromMediaId(state.mediaId)?.let { return it }
        val title = state.title
        if (!title.isNullOrBlank() && state.durSec > 0) {
            BiliApi.searchByTitle(title, state.durSec)?.let { return it.bvid }
        }
        return null
    }

    private suspend fun waitForSession(bvid: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val c = PlaybackBridge.biliController()
            if (c != null) {
                val st = c.playbackState
                val md = c.metadata
                val dur = BiliAdapter.durationMs(md)
                val id = BiliAdapter.mediaId(md)
                val title = BiliAdapter.title(md)
                val looksReady = st != null && st.state != 0 &&
                    (dur > 0 || !id.isNullOrBlank() || !title.isNullOrBlank())
                if (looksReady) {
                    CaptureEngine.log("session 就绪：state=${st.state} dur=$dur mediaId=${id ?: "-"}")
                    return true
                }
            }
            delay(400)
        }
        return false
    }

    private fun fail(msg: String): String {
        _status.value = msg
        CaptureEngine.log(msg)
        return msg
    }

    fun resetStatus() {
        _status.value = "待命"
    }

    suspend fun locate(state: FlowState): String? = withContext(Dispatchers.IO) { resolveBvid(state) }
}