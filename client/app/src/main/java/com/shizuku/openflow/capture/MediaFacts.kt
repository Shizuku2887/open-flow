package com.shizuku.openflow.capture

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock

/**
 * 通用播放事实：只依赖 Android 自己的 MediaMetadata / PlaybackState 语义。
 *
 * 这里不出现任何站点约定 —— B 站的 ARTIST=UP、`/bfs/live/` 封面、aid 编码规则都在 `bili` 包。
 * 任何遵守 Android 媒体规范、能在通知栏出现播放控件的 App，都能用这一套读状态。
 */
object MediaFacts {

    /** 一次采样里从播放会话读到的通用事实 */
    data class Snapshot(
        val mediaId: String?,
        val title: String?,
        val durMs: Long,
        val track: Int,
        /** 按锚点外推后的播放位置 */
        val positionMs: Long,
        /** 会话上报 position 的系统时刻（elapsedRealtime） */
        val updatedMs: Long,
        val playState: Int,
        val speed: Float,
        val seekable: Boolean,
    )

    /** 读一条会话的通用事实；连播放状态都没有时返回 null */
    fun snapshot(
        controller: MediaController,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Snapshot? {
        val st = controller.playbackState ?: return null
        val md = controller.metadata
        return Snapshot(
            mediaId = mediaId(md),
            title = title(md),
            durMs = durationMs(md),
            track = trackNumber(md),
            positionMs = estimatePositionMs(st, nowElapsedMs),
            updatedMs = st.lastPositionUpdateTime,
            playState = st.state,
            speed = st.playbackSpeed,
            seekable = canSeek(st),
        )
    }

    fun mediaId(md: MediaMetadata?): String? =
        md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { it.isNotBlank() }

    /** 标题：标准 TITLE 优先，再退到 description 的各个字段 */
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

    fun durationMs(md: MediaMetadata?): Long =
        try {
            md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        } catch (t: Throwable) {
            0L
        }

    /** 第几 P / 第几集；不是所有播放器都填 */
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
    fun estimatePositionMs(
        state: PlaybackState,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Long {
        val base = state.position.coerceAtLeast(0L)
        if (state.state != PlaybackState.STATE_PLAYING) return base
        val updated = state.lastPositionUpdateTime
        if (updated <= 0L || nowElapsedMs <= updated) return base
        val rate = state.playbackSpeed.toDouble()
        return (base + (nowElapsedMs - updated) * rate).toLong().coerceAtLeast(0L)
    }

    /** 诊断页自检：会话状态、进度锚点、动作位、metadata 里的关键标准字段 */
    fun describe(controller: MediaController): String {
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
            append(" keys=").append(keys)
        }
    }

    /**
     * 全量 metadata 转储。真机上 MEDIA_ID 为空时，靠这个找出内容 ID 藏在哪个 key。
     */
    fun dump(md: MediaMetadata?): String {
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
}