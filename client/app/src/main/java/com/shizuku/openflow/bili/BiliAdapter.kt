package com.shizuku.openflow.bili

import android.content.Context
import android.media.MediaMetadata
import com.shizuku.openflow.capture.MediaFacts

/**
 * 抗改版隔离层：B 站所有「metadata 约定」都收在这一个文件里。
 *
 * 只放 B 站自己的口径 —— 标准 key 的读取（标题/时长/进度外推）在 `capture/MediaFacts`，
 * 采集编排在 `capture/CaptureEngine`。B 站改了 metadata key / aid 编码 / 包名，只需要改这里。
 */
object BiliAdapter {
    const val PKG = "tv.danmaku.bili"
    const val PKG_ALT = "tv.danmaku.bilibili"

    fun isTarget(pkg: String?): Boolean = pkg == PKG || pkg == PKG_ALT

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
        val dur = MediaFacts.durationMs(md)
        val id = MediaFacts.mediaId(md)
        val idLooksLikeAid = id != null && id.length >= 15 && id.all { it.isDigit() }
        return dur <= 0L && !idLooksLikeAid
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

    fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(PKG, 0).versionName ?: "?"
    } catch (t: Throwable) {
        "未安装"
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