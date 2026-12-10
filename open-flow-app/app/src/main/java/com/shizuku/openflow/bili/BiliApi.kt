package com.shizuku.openflow.bili

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class BiliPage(
    val page: Int,
    val cid: String,
    val part: String,
    val durationSec: Long,
)

data class BiliVideo(
    val bvid: String,
    val aid: Long,
    val cid: String,
    val durationSec: Long,
    val title: String,
    val partName: String?,
    val pages: List<BiliPage>,
) {
    val pageCount: Int get() = if (pages.isEmpty()) 1 else pages.size

    fun page(p: Int): BiliPage? = pages.firstOrNull { it.page == p }

    /** 时长是否对得上（整稿或任一分P）。 */
    fun durationMatches(durSec: Long, toleranceSec: Long = 3L): Boolean =
        abs(durationSec - durSec) <= toleranceSec ||
            pages.any { abs(it.durationSec - durSec) <= toleranceSec }
}

/** 搜索兜底给出的候选，UI 里可以人工点选并记住。 */
data class SearchCandidate(
    val bvid: String,
    val title: String,
    val durationSec: Long,
    val diffSec: Long,
    val verified: Boolean = false,
)

/** 直播信息（B 站直播没有 bvid/cid，主键是 room_id）。 */
data class BiliLive(
    val roomId: Long,
    val title: String,
    val upName: String?,
    val cover: String?,
    val liveStatus: Int,
    val online: Long,
)

/**
 * 内容翻译层（三层降级）：
 *   1. mediaId(117…) → view?aid=        → bvid/cid/时长/分P   最准
 *   2. mediaId 像 room_id → 直播接口      → 直播间标题/UP/状态
 *   3. 标题+时长搜索                     → bvid（UGC 兜底）
 */
object BiliApi {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"

    private const val REFERER = "https://www.bilibili.com/"

    private const val TTL_VIEW_MS = 60L * 60 * 1000        // 1 小时
    private const val TTL_SEARCH_MS = 24L * 60 * 60 * 1000  // 24 小时
    private const val TTL_NEGATIVE_MS = 10L * 60 * 1000
    private const val MIN_SEARCH_GAP_MS = 1500L

    /** 第一遍严格，第二遍放宽——有些稿件 B 站返回的 duration 会差几秒。 */
    private const val TOLERANCE_TIGHT_SEC = 3L
    private const val TOLERANCE_LOOSE_SEC = 8L

    private data class CacheEntry(val at: Long, val video: BiliVideo?)

    private val viewCache = ConcurrentHashMap<String, CacheEntry>()
    private val searchCache = ConcurrentHashMap<String, CacheEntry>()
    private val candidateCache = ConcurrentHashMap<String, Pair<Long, List<SearchCandidate>>>()
    private val liveCache = ConcurrentHashMap<Long, Pair<Long, BiliLive?>>()
    private val liveSearchCache = ConcurrentHashMap<String, Pair<Long, BiliLive?>>()

    /** 搜索接口需要 buvid cookie，否则 412 */
    @Volatile
    private var buvidCookie: String? = null

    /** 取 buvid 失败后 5 分钟内不再重试，避免拖慢视频解析 */
    @Volatile
    private var buvidFailedAt: Long = 0L

    @Volatile private var lastSearchAt = 0L

    private val MIXIN = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    )

    @Volatile
    private var wbiKeys: Pair<String, Long>? = null

    /** 抖音式签名：/x/web-interface/wbi/search/type 不带 w_rid 会被 412 */
    private fun wbiMixinKey(): String? {
        val now = System.currentTimeMillis()
        wbiKeys?.let { (key, at) -> if (now - at < 3600_000L) return key }
        val body = httpGet("https://api.bilibili.com/x/web-interface/nav") ?: return null
        val root = body0(body) ?: return null
        val imgObj = root.optJSONObject("data")?.optJSONObject("wbi_img") ?: return null
        val img = imgObj.optString("img_url").orEmpty()
        val sub = imgObj.optString("sub_url").orEmpty()
        if (img.isBlank() || sub.isBlank()) return null
        val raw = img.substringAfterLast('/').substringBefore('.') +
            sub.substringAfterLast('/').substringBefore('.')
        val sb = StringBuilder()
        for (i in MIXIN) if (i < raw.length) sb.append(raw[i])
        val key = sb.toString().take(32)
        wbiKeys = key to now
        return key
    }

    private fun wbiQuery(params: Map<String, String>): String? {
        val mixin = wbiMixinKey() ?: return null
        val wts = System.currentTimeMillis() / 1000
        val base = params.toSortedMap().entries.joinToString("&") {
            "${it.key}=${android.net.Uri.encode(it.value)}"
        } + "&wts=$wts"
        val rid = md5Hex(base + mixin)
        return "$base&w_rid=$rid"
    }

    private fun md5Hex(text: String): String = try {
        val digest = java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray())
        digest.joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        ""
    }

    private fun body0(text: String?): JSONObject? = try {
        text?.let { JSONObject(it) }
    } catch (t: Throwable) {
        null
    }

    private val noiseWords = listOf(
        "中文版", "完整版", "官方", "高清", "超清", "首发", "预告", "MV", "Mv", "mv",
        "PV", "Pv", "pv", "主题曲", "片头曲", "片尾曲", "插曲", "翻唱", "现场版", "live",
        "Live", "4K", "1080P", "720P", "音频", "纯音乐"
    )

    fun cachedByAid(aid: Long): BiliVideo? = viewCache["aid:$aid"]?.takeIf {
        System.currentTimeMillis() - it.at < TTL_VIEW_MS
    }?.video

    suspend fun viewByAid(aid: Long): BiliVideo? {
        val key = "aid:$aid"
        viewCache[key]?.let { if (System.currentTimeMillis() - it.at < TTL_VIEW_MS) return it.video }
        val video = withContext(Dispatchers.IO) {
            fetch("https://api.bilibili.com/x/web-interface/view?aid=$aid")
        }
        viewCache[key] = CacheEntry(System.currentTimeMillis(), video)
        return video
    }

    suspend fun viewByBvid(bvid: String): BiliVideo? {
        val key = "bvid:$bvid"
        viewCache[key]?.let { if (System.currentTimeMillis() - it.at < TTL_VIEW_MS) return it.video }
        val video = withContext(Dispatchers.IO) {
            fetch("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
        }
        viewCache[key] = CacheEntry(System.currentTimeMillis(), video)
        return video
    }

    /** 按标题 + 时长反查：时长对得上 **且** 标题相似才认，避免「同长不同片」误配。 */
    suspend fun searchByTitle(title: String, durSec: Long): BiliVideo? {
        val cands = candidates(title, durSec)
        for (c in cands.take(3)) {
            val v = viewByBvid(c.bvid) ?: continue
            val tight = v.durationMatches(durSec, TOLERANCE_TIGHT_SEC)
            val loose = v.durationMatches(durSec, TOLERANCE_LOOSE_SEC)
            val sim = similarity(title, v.title)
            if ((tight && sim >= 0.35) || (loose && sim >= 0.6)) {
                return v
            }
        }
        return null
    }

    /** 归一化后的字符二 gram Jaccard 相似度（包含关系直接算 1）。 */
    fun similarity(a: String, b: String): Double {
        val x = normalize(a)
        val y = normalize(b)
        if (x.length < 4 || y.length < 4) return 0.0
        if (x.contains(y) || y.contains(x)) return 1.0
        val bx = bigrams(x)
        val by = bigrams(y)
        if (bx.isEmpty() || by.isEmpty()) return 0.0
        val inter = bx.count { it in by }
        val union = bx.size + by.size - inter
        return if (union <= 0) 0.0 else inter.toDouble() / union
    }

    private fun normalize(s: String): String = s.lowercase()
        .replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】〈〉·…—～~]"), "")

    private fun bigrams(s: String): Set<String> {
        if (s.length < 2) return emptySet()
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
        return out
    }

    /** 只出候选（不逐条二次确认，省请求），供 UI 人工点选。段长未知时也给候选（偏差记 -1）。 */
    suspend fun candidates(title: String, durSec: Long): List<SearchCandidate> {
        if (title.isBlank()) return emptyList()
        val cacheKey = "t:${title.take(60)}|$durSec"
        candidateCache[cacheKey]?.let { (at, list) ->
            val ttl = if (list.isEmpty()) TTL_NEGATIVE_MS else TTL_SEARCH_MS
            if (System.currentTimeMillis() - at < ttl) return list
        }

        val found = LinkedHashMap<String, SearchCandidate>()
        for (kw in variants(title)) {
            val raw = searchRaw(kw, durSec)
            for (c in raw) {
                val prev = found[c.bvid]
                if (prev == null || better(c, prev)) found[c.bvid] = c
            }
            // 已经拿到严格匹配就不必再换关键词打一轮
            if (durSec > 0 && found.values.any { it.diffSec in 0..TOLERANCE_TIGHT_SEC }) break
            if (durSec <= 0 && found.isNotEmpty()) break
        }

        val list = found.values
            .filter { durSec <= 0 || it.diffSec <= TOLERANCE_LOOSE_SEC }
            .sortedWith(
                compareBy<SearchCandidate>(
                    { if (it.diffSec < 0) Long.MAX_VALUE else it.diffSec },
                    { -similarity(title, it.title) }
                )
            )
            .take(6)
        candidateCache[cacheKey] = System.currentTimeMillis() to list
        return list
    }

    private fun better(a: SearchCandidate, b: SearchCandidate): Boolean {
        val da = if (a.diffSec < 0) Long.MAX_VALUE else a.diffSec
        val db = if (b.diffSec < 0) Long.MAX_VALUE else b.diffSec
        return da < db
    }

    private suspend fun searchRaw(keyword: String, durSec: Long): List<SearchCandidate> {
        rateLimit()
        val body = withContext(Dispatchers.IO) {
            fetchRaw(
                "https://api.bilibili.com/x/web-interface/search/type?search_type=video&page=1" +
                    "&keyword=" + java.net.URLEncoder.encode(keyword, "UTF-8")
            )
        } ?: return emptyList()

        val arr = try {
            JSONObject(body).optJSONObject("data")?.optJSONArray("result")
        } catch (t: Throwable) {
            null
        } ?: return emptyList()

        val out = ArrayList<SearchCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid", "")
            if (bvid.isBlank()) continue
            val d = parseDuration(o.optString("duration", ""))
            if (d <= 0) continue
            val rawTitle = stripTags(o.optString("title", ""))
            out.add(SearchCandidate(bvid, rawTitle, d, if (durSec > 0) abs(d - durSec) else -1L, false))
        }
        return out
    }

    /** 直播信息：room_id → 标题 / UP / 开播状态。缓存 30 秒。 */
    suspend fun liveInfo(roomId: Long): BiliLive? {
        if (roomId <= 0) return null
        liveCache[roomId]?.let { (at, live) ->
            if (System.currentTimeMillis() - at < 30_000L) return live
        }
        val body = withContext(Dispatchers.IO) {
            fetchRaw("https://api.live.bilibili.com/room/v1/Room/get_info?room_id=$roomId")
        }
        val live = body?.let { text ->
            try {
                val root = JSONObject(text)
                if (root.optInt("code", -1) != 0) return@let null
                val d = root.optJSONObject("data") ?: return@let null
                val id = d.optLong("room_id", roomId)
                val title = d.optString("title", "").ifBlank { "直播间 $id" }
                BiliLive(
                    roomId = id,
                    title = title,
                    upName = d.optString("uname", "").takeIf { it.isNotBlank() },
                    cover = d.optString("user_cover", "").takeIf { it.isNotBlank() },
                    liveStatus = d.optInt("live_status", 0),
                    online = d.optLong("online", 0L),
                )
            } catch (t: Throwable) {
                null
            }
        }
        liveCache[roomId] = System.currentTimeMillis() to live
        return live
    }

    /**
     * 直播 metadata 里没有房间号（MEDIA_ID 可能是 "00"），
     * 用「UP 名 + 直播间标题」搜直播分区反查 room_id。
     */
    suspend fun findLiveRoom(upName: String?, roomTitle: String?): BiliLive? {
        val keyword = upName?.trim()?.takeIf { it.isNotBlank() }
            ?: roomTitle?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        val cacheKey = "live:${keyword}|${roomTitle.orEmpty()}"
        liveSearchCache[cacheKey]?.let { (at, live) ->
            if (System.currentTimeMillis() - at < 5 * 60_000L) return live
        }

        val body = withContext(Dispatchers.IO) {
            // 优先走 wbi 签名（不带 w_rid 的旧接口现在常被 412）
            val signed = wbiQuery(
                mapOf(
                    "search_type" to "live_room",
                    "keyword" to keyword,
                    "page" to "1",
                )
            )
            val primary = signed?.let {
                httpGet("https://api.bilibili.com/x/web-interface/wbi/search/type?$it")
            }
            val primaryBody = body0(primary)
            if (primaryBody != null && primaryBody.optInt("code", -1) == 0) {
                primary
            } else {
                httpGet(
                    "https://api.bilibili.com/x/web-interface/search/type?search_type=live_room&page=1" +
                        "&keyword=" + java.net.URLEncoder.encode(keyword, "UTF-8")
                )
            }
        }
        val roomId = body?.let { text ->
            try {
                val root = JSONObject(text)
                if (root.optInt("code", -1) != 0) return@let null
                val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return@let null
                var best: Long? = null
                var bestScore = 0
                val wantUp = normalizeText(upName)
                val wantTitle = normalizeText(roomTitle)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val room = o.optLong("roomid", 0L)
                    if (room <= 0L) continue
                    val uname = normalizeText(o.optString("uname", ""))
                    val title = normalizeText(stripTags(o.optString("title", "")))
                    var score = 0
                    if (wantUp.isNotEmpty() && uname == wantUp) score += 3
                    else if (wantUp.isNotEmpty() && uname.isNotEmpty() &&
                        (uname.contains(wantUp) || wantUp.contains(uname))
                    ) score += 2
                    if (wantTitle.isNotEmpty() && title == wantTitle) score += 3
                    else if (wantTitle.isNotEmpty() && title.isNotEmpty() &&
                        (title.contains(wantTitle) || wantTitle.contains(title))
                    ) score += 2
                    if (score > bestScore) {
                        bestScore = score
                        best = room
                    }
                }
                if (bestScore >= 2) best else null
            } catch (t: Throwable) {
                null
            }
        }

        val live = roomId?.let { room ->
            liveInfo(room) ?: BiliLive(
                roomId = room,
                title = roomTitle?.takeIf { it.isNotBlank() } ?: keyword,
                upName = upName,
                cover = null,
                liveStatus = 1,
                online = 0,
            )
        }
        liveSearchCache[cacheKey] = System.currentTimeMillis() to live
        return live
    }

    /** UP 名 → mid → 直播间（直播搜索只返回"正在直播"的房间，UP 查询不受这个限制） */
    suspend fun roomByUname(uname: String?): BiliLive? {
        val keyword = uname?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val cacheKey = "uname:$keyword"
        liveSearchCache[cacheKey]?.let { (at, live) ->
            if (System.currentTimeMillis() - at < 10 * 60_000L) return live
        }

        val mid = withContext(Dispatchers.IO) {
            val signed = wbiQuery(
                mapOf("search_type" to "bili_user", "keyword" to keyword, "page" to "1")
            ) ?: return@withContext null
            val body = httpGet("https://api.bilibili.com/x/web-interface/wbi/search/type?$signed")
            try {
                val root = body0(body) ?: return@withContext null
                if (root.optInt("code", -1) != 0) return@withContext null
                val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return@withContext null
                var found: Long? = null
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("uname", "")
                    val id = o.optLong("mid", 0L)
                    if (id <= 0L) continue
                    if (found == null) found = id
                    if (normalizeText(name) == normalizeText(keyword)) {
                        found = id
                        break
                    }
                }
                found
            } catch (t: Throwable) {
                null
            }
        } ?: return null

        val live = roomByMid(mid)
        liveSearchCache[cacheKey] = System.currentTimeMillis() to live
        return live
    }

    /** mid → 直播间（不论是否在播） */
    suspend fun roomByMid(mid: Long): BiliLive? {
        if (mid <= 0L) return null
        val body = withContext(Dispatchers.IO) {
            httpGet("https://api.live.bilibili.com/room/v1/Room/getRoomInfoOld?mid=$mid")
        }
        return try {
            val root = body0(body) ?: return null
            if (root.optInt("code", -1) != 0) return null
            val d = root.optJSONObject("data") ?: return null
            val room = d.optLong("roomid", 0L)
            if (room <= 0L) return null
            BiliLive(
                roomId = room,
                title = d.optString("title", "").ifBlank { "直播间 $room" },
                upName = null,
                cover = d.optString("user_cover", "").takeIf { it.isNotBlank() },
                liveStatus = if (d.optInt("liveStatus", 0) > 0) 1 else 0,
                online = 0,
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun normalizeText(raw: String?): String =
        raw.orEmpty().lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")

    private suspend fun rateLimit() {
        val wait: Long
        synchronized(this) {
            val now = System.currentTimeMillis()
            wait = (MIN_SEARCH_GAP_MS - (now - lastSearchAt)).coerceAtLeast(0L)
            lastSearchAt = now + wait
        }
        if (wait > 0) delay(wait)
    }

    /** 关键词变体：原样 → 书名号内文本 → 去装饰符号 → 去噪声词 → 前 12 字 → 前 5 个词。 */
    private fun variants(title: String): List<String> {
        val raw = title.trim()
        val out = LinkedHashSet<String>()
        out += raw

        Regex("[《「【\\[]([^》」】\\]]{2,40})[》」】\\]]")
            .findAll(raw)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .forEach { out += it }

        val cleaned = raw
            .replace(Regex("[【】《》「」\\[\\]（）()<>\"'`~!！?？,，.。:：;；/\\\\|—–·]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isNotEmpty()) out += cleaned

        var stripped = cleaned
        for (w in noiseWords) stripped = stripped.replace(w, " ")
        stripped = stripped.replace(Regex("\\s+"), " ").trim()
        if (stripped.length >= 4) out += stripped

        if (cleaned.length > 12) out += cleaned.take(12)
        if (stripped.length > 12) out += stripped.take(12)

        val tokens = stripped.split(' ').filter { it.isNotBlank() }
        if (tokens.size >= 2) out += tokens.take(5).joinToString(" ")

        return out.filter { it.isNotBlank() }.distinct().take(6)
    }

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]+>"), "").replace("&quot;", "\"").trim()

    private fun parseDuration(s: String): Long {
        val parts = s.trim().split(":").mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0L
        }
    }

    private fun fetch(url: String): BiliVideo? {
        val body = fetchRaw(url) ?: return null
        return try {
            val root = JSONObject(body)
            if (root.optInt("code", -1) != 0) return null
            val d = root.optJSONObject("data") ?: return null
            val bvid = d.optString("bvid", "")
            if (bvid.isBlank()) return null
            val pages = mutableListOf<BiliPage>()
            val arr = d.optJSONArray("pages")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    pages += BiliPage(
                        page = p.optInt("page", i + 1),
                        cid = p.optString("cid", ""),
                        part = p.optString("part", ""),
                        durationSec = p.optLong("duration", 0L),
                    )
                }
            }
            val firstCid = pages.firstOrNull()?.cid ?: d.optString("cid", "")
            BiliVideo(
                bvid = bvid,
                aid = d.optLong("aid", 0L),
                cid = firstCid,
                durationSec = d.optLong("duration", pages.firstOrNull()?.durationSec ?: 0L),
                title = d.optString("title", ""),
                partName = pages.firstOrNull()?.part?.takeIf { it.isNotBlank() },
                pages = pages,
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun fetchRaw(url: String): String? = httpGet(url)

    /** 带上 buvid cookie 的 GET（搜索接口不带会是 412） */
    private fun httpGet(url: String, withCookie: Boolean = true): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Referer", REFERER)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        if (withCookie) {
            buvidCookie()?.let { conn.setRequestProperty("Cookie", it) }
        }
        try {
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    } catch (t: Throwable) {
        null
    }

    /** 首次搜索前取一个 buvid3，之后复用 */
    private fun buvidCookie(): String? {
        buvidCookie?.let { return it }
        if (System.currentTimeMillis() - buvidFailedAt < 5 * 60_000L) return null
        synchronized(this) {
            buvidCookie?.let { return it }
            if (System.currentTimeMillis() - buvidFailedAt < 5 * 60_000L) return null
            val body = httpGet("https://api.bilibili.com/x/frontend/finger/spi", withCookie = false)
            val b3 = body?.let {
                try {
                    JSONObject(it).optJSONObject("data")?.optString("b_3", "")
                } catch (t: Throwable) {
                    null
                }
            }
            if (b3.isNullOrBlank()) {
                buvidFailedAt = System.currentTimeMillis()
                return null
            }
            buvidCookie = "buvid3=$b3"
            return buvidCookie
        }
    }
}