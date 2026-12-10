package com.shizuku.openflow.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * 流转状态对象。字段与旧方案定稿的契约一致：
 * 采集端只负责填，B 端只负责读 + 补偿。
 *
 * positionMs 是「采集时刻 ts 的推算位置」，所以 B 端补偿时统一用：
 *   pos(t) = positionMs + (t - ts) * (playState == PLAYING ? speed : 0)
 */
data class FlowState(
    val deviceId: String,
    val ts: Double,
    val seq: Long,
    val app: String,
    val active: Boolean,
    val playState: Int,
    val positionMs: Long,
    val updatedMs: Long,
    val speed: Float,
    val title: String? = null,
    val mediaId: String? = null,
    val bvid: String? = null,
    val cid: String? = null,
    val p: Int = 1,
    val pageCount: Int = 1,
    val partName: String? = null,
    val durSec: Long = 0L,
    val confidence: String = "none",
    val seekable: Boolean = false,
    /** 后端标记的公用设备（电视等） */
    val shared: Boolean = false,
    /** 是否直播（直播没有 bvid/cid，只有 room_id） */
    val live: Boolean = false,
    val roomId: Long? = null,
    /** 本机内网 IP：路由器抓包提示按 IP 匹配设备 */
    val lanIp: String? = null,
    /**
     * 后端登记的归属账号（null = 还没用「设备匹配」6 位码绑定）。
     * 未绑定的设备在服务端只看得见自己 + 公用设备，跨设备接续不可用。
     */
    val userId: Long? = null,
) {
    val isPlaying: Boolean get() = playState == 3

    /** 是否已绑定后台账号 */
    val bound: Boolean get() = userId != null

    /** 任意时刻的推算进度（秒）。 */
    fun positionSecAt(nowMs: Long): Double {
        if (!active) return positionMs / 1000.0
        val delta = (nowMs / 1000.0) - ts
        val rate = if (isPlaying) speed.toDouble() else 0.0
        return (positionMs / 1000.0 + delta * rate).coerceAtLeast(0.0)
    }

    fun positionSecAt(): Double = positionSecAt(System.currentTimeMillis())

    /** 有没有可信的定位入口。 */
    val readable: Boolean get() = !bvid.isNullOrBlank() || !mediaId.isNullOrBlank()

    /** 线上格式（snake_case，对应 open-flow-server 的 FlowStatePayload）。 */
    fun toJson(): JSONObject = JSONObject().apply {
        put("device_id", deviceId)
        put("ts", ts)
        put("seq", seq)
        put("app", app)
        put("active", active)
        put("play_state", playState)
        put("position_ms", positionMs)
        put("updated_ms", updatedMs)
        put("speed", speed.toDouble())
        put("dur_sec", durSec)
        put("p", p)
        put("page_count", pageCount)
        put("confidence", confidence)
        put("seekable", seekable)
        put("live", live)
        if (roomId != null) put("room_id", roomId) else put("room_id", JSONObject.NULL)
        putNullable("title", title)
        putNullable("media_id", mediaId)
        putNullable("bvid", bvid)
        putNullable("cid", cid)
        putNullable("part_name", partName)
        putNullable("lan_ip", lanIp)
    }

    private fun JSONObject.putNullable(key: String, value: String?) {
        if (value == null) put(key, JSONObject.NULL) else put(key, value)
    }

    companion object {
        private fun str(o: JSONObject, vararg keys: String): String? {
            for (k in keys) {
                if (!o.has(k) || o.isNull(k)) continue
                val v = o.optString(k, "")
                if (v.isNotBlank()) return v
            }
            return null
        }

        private fun lng(o: JSONObject, vararg keys: String): Long? {
            for (k in keys) {
                if (!o.has(k) || o.isNull(k)) continue
                return o.optLong(k, 0L)
            }
            return null
        }

        private fun dbl(o: JSONObject, vararg keys: String): Double? {
            for (k in keys) {
                if (!o.has(k) || o.isNull(k)) continue
                return o.optDouble(k, 0.0)
            }
            return null
        }

        fun fromJson(o: JSONObject): FlowState? {
            val deviceId = str(o, "device_id", "deviceId") ?: return null
            return FlowState(
                deviceId = deviceId,
                ts = dbl(o, "ts") ?: 0.0,
                seq = lng(o, "seq") ?: 0L,
                app = str(o, "app") ?: "",
                active = o.optBoolean("active", false),
                playState = (lng(o, "play_state", "playState") ?: 0L).toInt(),
                positionMs = lng(o, "position_ms", "positionMs") ?: 0L,
                updatedMs = lng(o, "updated_ms", "updatedMs") ?: 0L,
                speed = (dbl(o, "speed") ?: 1.0).toFloat(),
                title = str(o, "title"),
                mediaId = str(o, "media_id", "mediaId"),
                bvid = str(o, "bvid"),
                cid = str(o, "cid"),
                p = (lng(o, "p") ?: 1L).toInt(),
                pageCount = (lng(o, "page_count", "pageCount") ?: 1L).toInt(),
                partName = str(o, "part_name", "partName"),
                durSec = lng(o, "dur_sec", "durSec") ?: 0L,
                confidence = str(o, "confidence") ?: "none",
                seekable = o.optBoolean("seekable", false),
                shared = o.optBoolean("shared", false),
                live = o.optBoolean("live", false),
                roomId = lng(o, "room_id", "roomId")?.takeIf { it > 0 },
                lanIp = str(o, "lan_ip", "lanIp"),
                userId = lng(o, "user_id", "userId")?.takeIf { it > 0 },
            )
        }

        fun listFromJson(arr: JSONArray): List<FlowState> = buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { fromJson(it) }?.let { add(it) }
            }
        }
    }
}