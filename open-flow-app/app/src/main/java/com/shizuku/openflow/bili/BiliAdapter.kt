package com.shizuku.openflow.bili

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock

/**
 * 抗改版隔离层：B 站所有「不确定点」都收在这一个文件里。
 *
 * B 站改了 metadata key / actions / package name，只需要改这里，
 * 上层采集与复现逻辑不用动。
 */
object BiliAdapter {
    const val PKG = "tv.danmaku.bili"
    private const val PKG_ALT = "tv.danmaku.bilibili"

    fun isTarget(pkg: String?): Boolean = pkg == PKG || pkg == PKG_ALT

    fun mediaId(md: MediaMetadata?): String? =
        md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { it.isNotBlank() }

    fun title(md: MediaMetadata?): String? {
        val t = md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
        if (t != null) return t
        return md?.description?.let { d ->
            val desc = d.description?.toString()?.takeIf { it.isNotBlank() }
            val sub = d.subtitle?.toString()?.takeIf { it.isNotBlank() }
            val name = d.title?.toString()?.takeIf { it.isNotBlank() }
            name ?: desc ?: sub
        }
    }

    fun subtitle(md: MediaMetadata?): String? =
        md?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }

    /** 直播时的 UP 名（B 站塞在 ARTIST） */
    fun upName(md: MediaMetadata?): String? =
        md?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }

    /** 直播时的直播间标题（B 站塞在 DISPLAY_SUBTITLE） */
    fun roomTitle(md: MediaMetadata?): String? =
        md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }
            ?: md?.description?.subtitle?.toString()?.takeIf { it.isNotBlank() }

    /**
     * 直播判定（宁可漏判，也不要把普通视频误判成直播）：
     *   强信号：封面在 /bfs/live/ 下（普通视频是 /bfs/archive/）
     *   弱信号：标题含「正在直播」**且**没有时长 **且** mediaId 不像 aid（"00"/空）
     * 真机样本：ALBUM_ART_URI=…/bfs/live/user_cover/xxx.jpg，
     *          ARTIST=UP 名，DISPLAY_SUBTITLE=直播间标题，MEDIA_ID="00"。
     */
    fun isLiveMeta(md: MediaMetadata?): Boolean {
        if (md == null) return false
        val art = try {
            md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
        } catch (t: Throwable) {
            null
        }
        if (art != null && art.contains("/bfs/live/")) return true

        val title = try {
            md.getString(MediaMetadata.METADATA_KEY_TITLE)
        } catch (t: Throwable) {
            null
        }
        if (title.isNullOrBlank() || !title.contains("正在直播")) return false

        // 弱信号必须同时满足：没有时长、mediaId 不是 aid（视频的 mediaId 是 15+ 位数字）
        val dur = durationMs(md)
        val id = mediaId(md)
        val idLooksLikeAid = id != null && id.length >= 15 && id.all { it.isDigit() }
        return dur <= 0L && !idLooksLikeAid
    }

    fun durationMs(md: MediaMetadata?): Long =
        try {
            md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        } catch (t: Throwable) {
            0L
        }

    /** 部分版本填了，不确定；填了就能直接定位第几 P。 */
    fun trackNumber(md: MediaMetadata?): Int =
        try {
            (md?.getLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER) ?: 0L).toInt()
        } catch (t: Throwable) {
            0
        }

    fun canSeek(state: PlaybackState?): Boolean =
        state != null && (state.actions and PlaybackState.ACTION_SEEK_TO.toLong()) != 0L

    fun canPlayPause(state: PlaybackState?): Boolean =
        state != null && (state.actions and PlaybackState.ACTION_PLAY_PAUSE.toLong()) != 0L

    /**
     * 锚点推算：position 是「上次 setPlaybackState 那一刻」的快照，
     * 只有 state=PLAYING 时才随时间前进。
     */
    fun estimatePositionMs(state: PlaybackState, nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        val base = state.position.coerceAtLeast(0L)
        if (state.state != PlaybackState.STATE_PLAYING) return base
        val updated = state.lastPositionUpdateTime
        if (updated <= 0L || nowElapsedMs <= updated) return base
        val rate = state.playbackSpeed.toDouble()
        return (base + (nowElapsedMs - updated) * rate).toLong().coerceAtLeast(0L)
    }

    /** mediaId 是 117... 这种 64 位 aid。 */
    fun aidFromMediaId(mediaId: String?): Long? {
        val raw = mediaId?.trim() ?: return null
        if (raw.isEmpty() || !raw.all { it.isDigit() }) return null
        return raw.toLongOrNull()
    }

    /**
     * 真机实测（2026-12）：B 站的 mediaId = aid * 10 + (分P序号 - 1)。
     * 例：aid=117751007937805 → mediaId=1177510079378050，直接把整串当 aid 查会 -404。
     *
     * 所以这里给出候选顺序，由调用方用「时长」做二次校验挑出正确那个。
     */
    fun aidCandidates(mediaId: String?): List<Long> {
        val raw = aidFromMediaId(mediaId) ?: return emptyList()
        val out = LinkedHashSet<Long>()
        // 16 位及以上明显是「放大过」的 id，先试 /10
        if (raw >= 1_000_000_000_000_000L) {
            out.add(raw / 10)
            out.add(raw)
        } else {
            out.add(raw)
            if (raw % 10L == 0L) out.add(raw / 10)
        }
        return out.filter { it > 0L }
    }

    /** mediaId 里编码的分P序号（1 起）；拿不到返回 null。 */
    fun pageHint(mediaId: String?): Int? {
        val raw = aidFromMediaId(mediaId) ?: return null
        if (raw < 1_000_000_000_000_000L) return null
        val rem = (raw % 10L).toInt()
        return rem + 1
    }

    /** 有些版本会直接塞 BV 号进 mediaId。 */
    fun bvidFromMediaId(mediaId: String?): String? {
        val raw = mediaId?.trim() ?: return null
        return if (raw.startsWith("BV") && raw.length in 12..14) raw else null
    }

    /**
     * mediaId 像不像直播房间号：纯数字、3–10 位。
     * （aid 现在都是 15 位以上，room_id 通常 5–9 位，区分明显）
     */
    fun liveRoomCandidate(mediaId: String?): Long? {
        val raw = mediaId?.trim() ?: return null
        if (raw.isEmpty() || !raw.all { it.isDigit() }) return null
        if (raw.length < 3 || raw.length > 10) return null
        return raw.toLongOrNull()?.takeIf { it > 100 }
    }

    fun selfCheck(controller: MediaController?): String {
        if (controller == null) return "session=null（B 站未在播放 / 通知使用权未开）"
        val st = controller.playbackState
        val md = controller.metadata
        val keys = try {
            md?.keySet()?.joinToString(",") ?: "-"
        } catch (t: Throwable) {
            "-"
        }
        val actions = st?.actions ?: 0L
        val pos = st?.position ?: -1L
        val upd = st?.lastPositionUpdateTime ?: -1L
        val est = if (st != null) estimatePositionMs(st) else -1L
        return buildString {
            append("pkg=").append(controller.packageName)
            append(" state=").append(st?.state ?: -1)
            append(" speed=").append(st?.playbackSpeed ?: 0f)
            append(" pos=").append(pos)
            append(" updated=").append(upd)
            append(" est=").append(est)
            append(" actions=0x").append(java.lang.Long.toHexString(actions))
            append(" seek=").append(canSeek(st))
            append(" dur=").append(durationMs(md))
            append(" mediaId=").append(mediaId(md) ?: "-")
            append(" aidCand=").append(aidCandidates(mediaId(md)).joinToString(","))
            append(" pHint=").append(pageHint(mediaId(md)) ?: "-")
            append(" keys=").append(keys)
        }
    }

    fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(PKG, 0).versionName ?: "?"
    } catch (t: Throwable) {
        "未安装"
    }

    /**
     * 全量 metadata 转储。真机上 MEDIA_ID 为空时，靠这个找出 aid/BV 到底藏在哪个 key。
     */
    fun dumpMetadata(md: MediaMetadata?): String {
        if (md == null) return "metadata=null"
        val sb = StringBuilder()
        try {
            for (k in md.keySet()) {
                var v: String? = null
                try {
                    v = md.getText(k)?.toString()
                } catch (_: Throwable) {
                }
                if (v.isNullOrBlank()) try {
                    v = md.getString(k)
                } catch (_: Throwable) {
                }
                if (v.isNullOrBlank()) {
                    val l = try {
                        md.getLong(k)
                    } catch (_: Throwable) {
                        0L
                    }
                    if (l != 0L) v = l.toString()
                }
                if (v.isNullOrBlank()) {
                    try {
                        if (md.getBitmap(k) != null) v = "<bitmap>"
                    } catch (_: Throwable) {
                    }
                }
                sb.append(k).append('=').append(v ?: "-").append('\n')
            }
        } catch (t: Throwable) {
            sb.append("dump error: ").append(t.message).append('\n')
        }
        val d = md.description
        sb.append("desc.title=").append(d?.title ?: "-").append('\n')
        sb.append("desc.subtitle=").append(d?.subtitle ?: "-").append('\n')
        sb.append("desc.description=").append(d?.description ?: "-").append('\n')
        sb.append("desc.extras.keys=").append(d?.extras?.keySet()?.joinToString(",") ?: "-").append('\n')
        return sb.toString().trim()
    }

    private val bvPattern = Regex("BV[0-9A-Za-z]{10}")
    private val aidPattern = Regex("(?<![0-9])(\\d{11,19})(?![0-9])")

    /** mediaId 为空时的补救：扫所有 metadata 字符串值找 BV。 */
    fun extractBvid(md: MediaMetadata?): String? {
        if (md == null) return null
        for (k in md.keySet()) {
            val s = try {
                md.getText(k)?.toString() ?: md.getString(k)
            } catch (t: Throwable) {
                null
            } ?: continue
            bvPattern.find(s)?.let { return it.value }
        }
        md.description?.toString()?.let { s ->
            bvPattern.find(s)?.let { return it.value }
        }
        return null
    }

    /** 再退一步：扫 metadata 里的 11–19 位数字当 aid（117… 那种）。 */
    fun extractAid(md: MediaMetadata?): Long? {
        if (md == null) return null
        for (k in md.keySet()) {
            val s = try {
                md.getText(k)?.toString() ?: md.getString(k)
            } catch (t: Throwable) {
                null
            } ?: continue
            if (s.startsWith("BV")) continue
            aidPattern.find(s)?.value?.toLongOrNull()?.let { if (it > 1000) return it }
        }
        return null
    }
}