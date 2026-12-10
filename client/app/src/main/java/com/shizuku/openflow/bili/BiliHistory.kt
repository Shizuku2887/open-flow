package com.shizuku.openflow.bili

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 从 B 站"观看历史"里读到的直播条目 */
data class LiveHistoryEntry(
    val roomId: Long,
    val title: String,
    val upName: String?,
    val upMid: Long?,
    val viewAt: Long,
    val live: Boolean,
)

/** 从"观看历史"里读到的视频条目（用于会话缺失时兜底标题/进度） */
data class VideoHistoryEntry(
    val bvid: String?,
    val title: String,
    val author: String?,
    val progressSec: Long,
    val durationSec: Long,
    val viewAt: Long,
)

/**
 * 观看历史接口（需要登录 cookie）：
 *   GET /x/web-interface/history/cursor
 * 直播条目里 history.business="live"、history.oid=room_id，uri 形如 live.bilibili.com/<room>。
 * 只在"本机确实在放直播"时用来补房间号，不当成"正在播放"的判据。
 */
object BiliHistory {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
    private const val API =
        "https://api.bilibili.com/x/web-interface/history/cursor?max=0&view_at=0&business="

    suspend fun latestLive(cookie: String, windowSec: Long = 900L): LiveHistoryEntry? =
        withContext(Dispatchers.IO) {
            val body = try {
                fetch(cookie)
            } catch (t: Throwable) {
                null
            } ?: return@withContext null

            try {
                val root = JSONObject(body)
                if (root.optInt("code", -1) != 0) return@withContext null
                val list = root.optJSONObject("data")?.optJSONArray("list") ?: return@withContext null
                val now = System.currentTimeMillis() / 1000
                var best: LiveHistoryEntry? = null
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val hist = item.optJSONObject("history") ?: continue
                    val business = hist.optString("business", "")
                    if (business != "live") continue

                    val oid = hist.optLong("oid", 0L)
                    val uriRoom = Regex("/live/(\\d+)")
                        .find(item.optString("uri", ""))?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val roomId = oid.takeIf { it > 0L } ?: uriRoom ?: continue

                    val viewAt = item.optLong("view_at", 0L)
                    if (viewAt > 0L && now - viewAt > windowSec) continue

                    val entry = LiveHistoryEntry(
                        roomId = roomId,
                        title = item.optString("title", "").ifBlank { "直播间 $roomId" },
                        upName = item.optString("author_name", "").takeIf { it.isNotBlank() },
                        upMid = item.optLong("author_mid", 0L).takeIf { it > 0L },
                        viewAt = viewAt,
                        live = item.optInt("live_status", 0) > 0,
                    )
                    if (best == null || entry.viewAt > best.viewAt) best = entry
                }
                best
            } catch (t: Throwable) {
                null
            }
        }

    /** 最近看过的视频（archive/pgc），用于"视频页但没有会话"时兜底 */
    suspend fun latestVideo(cookie: String, windowSec: Long = 900L): VideoHistoryEntry? =
        withContext(Dispatchers.IO) {
            val body = try {
                fetch(cookie)
            } catch (t: Throwable) {
                null
            } ?: return@withContext null

            try {
                val root = JSONObject(body)
                if (root.optInt("code", -1) != 0) return@withContext null
                val list = root.optJSONObject("data")?.optJSONArray("list") ?: return@withContext null
                val now = System.currentTimeMillis() / 1000
                var best: VideoHistoryEntry? = null
                var bestAt = 0L
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val hist = item.optJSONObject("history") ?: continue
                    val business = hist.optString("business", "")
                    if (business != "archive" && business != "pgc") continue

                    val viewAt = item.optLong("view_at", 0L)
                    if (viewAt > 0L && now - viewAt > windowSec) continue
                    if (viewAt < bestAt) continue

                    bestAt = viewAt
                    best = VideoHistoryEntry(
                        bvid = item.optString("bvid", "").takeIf { it.isNotBlank() },
                        title = item.optString("title", "").ifBlank { "（历史视频）" },
                        author = item.optString("author_name", "").takeIf { it.isNotBlank() },
                        progressSec = item.optLong("progress", 0L).coerceAtLeast(0L),
                        durationSec = item.optLong("duration", 0L).coerceAtLeast(0L),
                        viewAt = viewAt,
                    )
                }
                best
            } catch (t: Throwable) {
                null
            }
        }

    private fun fetch(cookie: String): String? {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Referer", "https://www.bilibili.com/")
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        conn.setRequestProperty("Cookie", cookie)
        return try {
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}