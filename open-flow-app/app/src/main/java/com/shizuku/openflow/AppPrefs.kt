package com.shizuku.openflow

import android.content.Context
import android.os.Build
import java.util.UUID

/**
 * 全部可调参数集中在这里，方便和 open-flow-server（Rust 后端）对齐。
 */
object AppPrefs {
    private const val FILE = "open_flow"

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun deviceId(c: Context): String {
        val p = sp(c)
        val saved = p.getString("deviceId", null)
        if (!saved.isNullOrBlank()) return saved
        val model = (Build.MODEL ?: "android")
            .replace(Regex("[^A-Za-z0-9]"), "")
            .take(12)
            .ifBlank { "android" }
        val id = "$model-${UUID.randomUUID().toString().replace("-", "").take(4)}"
        p.edit().putString("deviceId", id).apply()
        return id
    }

    /** 后端根地址，例如 http://192.168.8.10:3322（不带 /api，代码里自己拼）。 */
    fun backendUrl(c: Context): String = sp(c).getString("backendUrl", "") ?: ""
    fun setBackendUrl(c: Context, v: String) = sp(c).edit().putString("backendUrl", normalize(v)).apply()

    /** 设备注册口令（后端 [flow] register_secret；留空则后端免口令注册）。 */
    fun registerSecret(c: Context): String = sp(c).getString("registerSecret", "") ?: ""
    fun setRegisterSecret(c: Context, v: String) = sp(c).edit().putString("registerSecret", v.trim()).apply()

    /** 后端签发的设备 token（X-Device-Token）。 */
    fun deviceToken(c: Context): String = sp(c).getString("deviceToken", "") ?: ""
    fun setDeviceToken(c: Context, v: String) = sp(c).edit().putString("deviceToken", v.trim()).apply()
    fun clearDeviceToken(c: Context) = sp(c).edit().remove("deviceToken").apply()

    fun backendConfigured(c: Context): Boolean = backendUrl(c).isNotBlank()

    /** 是否已走完初次启动引导；跳过也记为 true，设置页可重新运行。 */
    fun onboarded(c: Context): Boolean = sp(c).getBoolean("onboarded", false)
    fun setOnboarded(c: Context, v: Boolean) = sp(c).edit().putBoolean("onboarded", v).apply()

    /** 桌面小组件的设备缓存（FlowState 线上 JSON 数组），由 FlowService / 前台轮询写入。 */
    fun widgetCache(c: Context): String = sp(c).getString("widgetCache", "") ?: ""
    fun setWidgetCache(c: Context, v: String) = sp(c).edit().putString("widgetCache", v).apply()

    fun sampleMs(c: Context): Int = sp(c).getInt("sampleMs", 2000)
    fun uploadMs(c: Context): Int = sp(c).getInt("uploadMs", 5000)

    /** 接管成功后自动暂停源端（握手 ack → pause）。 */
    fun autoPause(c: Context): Boolean = sp(c).getBoolean("autoPause", true)
    fun setAutoPause(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoPause", v).apply()

    fun autoStart(c: Context): Boolean = sp(c).getBoolean("autoStart", true)
    fun setAutoStart(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoStart", v).apply()

    /** 归一化：去掉尾部 `/` 和误填的 `/api`。 */
    private fun normalize(raw: String): String {
        var v = raw.trim()
        while (v.endsWith("/")) v = v.dropLast(1)
        if (v.endsWith("/api")) v = v.dropLast(4)
        return v
    }

    // ── 人工校正记忆：标题+时长 → BV（搜索兜底失败时点选一次，之后自动命中） ──

    private const val KEY_OVERRIDES = "overrides"
    private const val MAX_OVERRIDES = 200

    private fun readOverrides(c: Context): MutableMap<String, String> {
        val raw = sp(c).getString(KEY_OVERRIDES, null) ?: return mutableMapOf()
        return try {
            val o = org.json.JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = o.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
            map
        } catch (t: Throwable) {
            mutableMapOf()
        }
    }

    fun overrideFor(c: Context, key: String): String? = readOverrides(c)[key]

    fun setOverride(c: Context, key: String, bvid: String) {
        if (key.isBlank() || bvid.isBlank()) return
        val map = readOverrides(c)
        map[key] = bvid
        val trimmed = if (map.size > MAX_OVERRIDES) {
            map.entries.toList().takeLast(MAX_OVERRIDES).associate { it.key to it.value }
        } else {
            map
        }
        val o = org.json.JSONObject()
        trimmed.forEach { (k, v) -> o.put(k, v) }
        sp(c).edit().putString(KEY_OVERRIDES, o.toString()).apply()
    }

    fun overrides(c: Context): Map<String, String> = readOverrides(c).toMap()

    fun clearOverrides(c: Context) = sp(c).edit().remove(KEY_OVERRIDES).apply()

    // ── 直播间记忆：UP 名 / 直播间标题 → room_id（读不到标题的布局，手输一次后永久复用）──

    private const val KEY_ROOMS = "live_rooms"
    private const val MAX_ROOMS = 200

    private fun readRooms(c: Context): MutableMap<String, Long> {
        val raw = sp(c).getString(KEY_ROOMS, null) ?: return mutableMapOf()
        return try {
            val o = org.json.JSONObject(raw)
            val map = LinkedHashMap<String, Long>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = o.optLong(k, 0L)
                if (k.isNotBlank() && v > 0L) map[k] = v
            }
            map
        } catch (t: Throwable) {
            mutableMapOf()
        }
    }

    private fun roomKey(kind: String, value: String): String {
        val norm = value.trim().lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）《》【】·…—～~]"), "")
        return if (norm.isBlank()) "" else "$kind:$norm"
    }

    fun savedRoomByUp(c: Context, up: String?): Long? {
        val key = up?.let { roomKey("up", it) } ?: return null
        return readRooms(c)[key]
    }

    fun savedRoomByTitle(c: Context, title: String?): Long? {
        val key = title?.let { roomKey("title", it) } ?: return null
        return readRooms(c)[key]
    }

    fun saveRoom(c: Context, up: String?, title: String?, roomId: Long) {
        if (roomId <= 0L) return
        val map = readRooms(c)
        up?.let { raw ->
            val k = roomKey("up", raw)
            if (k.isNotBlank()) map[k] = roomId
        }
        title?.let { raw ->
            val k = roomKey("title", raw)
            if (k.isNotBlank()) map[k] = roomId
        }
        if (map.isEmpty()) return
        val trimmed = if (map.size > MAX_ROOMS) {
            map.entries.toList().takeLast(MAX_ROOMS).associate { it.key to it.value }
        } else {
            map
        }
        val o = org.json.JSONObject()
        trimmed.forEach { (k, v) -> o.put(k, v) }
        sp(c).edit().putString(KEY_ROOMS, o.toString()).apply()
    }

    fun rooms(c: Context): Map<String, Long> = readRooms(c).toMap()
    fun clearRooms(c: Context) = sp(c).edit().remove(KEY_ROOMS).apply()
}