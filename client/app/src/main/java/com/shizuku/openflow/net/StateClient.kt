package com.shizuku.openflow.net

import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.model.PendingTakeover
import com.shizuku.openflow.model.TakeoverOutcome
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class DeviceRegistration(val deviceId: String, val token: String)

data class UploadResult(
    val ok: Boolean,
    val accepted: Boolean = true,
    val commands: List<String> = emptyList(),
    val pending: List<PendingTakeover> = emptyList(),
    val error: String? = null,
    val status: Int = 0,
)

data class PairingResult(
    val ok: Boolean,
    val deviceId: String? = null,
    val message: String = "",
)

/**
 * open-flow-server（Rust）客户端。
 *
 * 约定（见 docs/API.md）：
 *   - 路径前缀 /api/flow
 *   - 回包信封 {"code":200,"message":"Success","data":{...}}
 *   - 设备鉴权头 X-Device-Token，注册口令头 X-Register-Secret（可选）
 */
object StateClient {
    private const val TIMEOUT_MS = 4000

    private fun url(base: String, path: String): String = base.trimEnd('/') + "/api" + path

    fun register(
        base: String,
        deviceId: String,
        name: String,
        model: String,
        secret: String,
    ): DeviceRegistration? {
        val body = JSONObject().apply {
            put("device_id", deviceId)
            put("name", name)
            put("model", model)
        }.toString()
        val (code, text) = try {
            request("POST", url(base, "/flow/devices/register"), null, body, secret)
        } catch (t: Throwable) {
            return null
        }
        if (code !in 200..299) return null
        val data = envelopeData(text) ?: return null
        val token = data.optString("token", "")
        if (token.isBlank()) return null
        return DeviceRegistration(data.optString("device_id", deviceId), token)
    }

    fun upload(base: String, token: String, state: FlowState): UploadResult {
        val (code, text) = try {
            request("POST", url(base, "/flow/state"), token, state.toJson().toString(), null)
        } catch (t: Throwable) {
            return UploadResult(false, error = t.message ?: t.javaClass.simpleName)
        }
        if (code !in 200..299) {
            return UploadResult(false, error = envelopeMessage(text) ?: "HTTP $code", status = code)
        }
        val data = envelopeData(text)
            ?: return UploadResult(false, error = "bad envelope", status = code)

        val cmds = mutableListOf<String>()
        data.optJSONArray("commands")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { cmds += it }
            }
        }
        return UploadResult(
            ok = true,
            accepted = data.optBoolean("accepted", true),
            commands = cmds,
            pending = parsePending(data.optJSONArray("pending")),
            status = code,
        )
    }

    private fun parsePending(arr: org.json.JSONArray?): List<PendingTakeover> {
        if (arr == null) return emptyList()
        val out = ArrayList<PendingTakeover>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += PendingTakeover(
                id = id,
                bvid = o.optString("bvid", ""),
                fromDeviceId = o.optString("from_device_id", ""),
                createdAt = o.optLong("created_at", 0L),
                expiresAt = o.optLong("expires_at", 0L),
            )
        }
        return out
    }

    /** 设备匹配：用网页生成的 6 位匹配码绑定后台账号。 */
    fun claimPairing(base: String, token: String, code: String): PairingResult {
        val normalized = code.trim().uppercase()
        if (normalized.length < 4) return PairingResult(false, message = "匹配码不合法")
        val body = JSONObject().put("code", normalized).toString()
        val (httpCode, text) = try {
            request("POST", url(base, "/flow/pairings/claim"), token, body, null)
        } catch (t: Throwable) {
            return PairingResult(false, message = t.message ?: t.javaClass.simpleName)
        }
        val root = envelope(text)
        if (httpCode !in 200..299 || root?.optInt("code", 0) != 200) {
            val msg = root?.optString("message", "").orEmpty().ifBlank { "HTTP $httpCode" }
            return PairingResult(false, message = msg)
        }
        val data = root.optJSONObject("data")
        return PairingResult(true, data?.optString("device_id"), "匹配成功")
    }

    fun listDevices(base: String, token: String): List<FlowState> {
        val (code, text) = try {
            request("GET", url(base, "/flow/devices"), token, null, null)
        } catch (t: Throwable) {
            return emptyList()
        }
        if (code !in 200..299) return emptyList()
        val data = envelopeData(text) ?: return emptyList()
        val arr = data.optJSONArray("devices") ?: return emptyList()
        return FlowState.listFromJson(arr)
    }

    /** 发起接管。公用设备 → 后端会转成待确认请求（pending=true）。直播只传 roomId。 */
    fun takeover(
        base: String,
        token: String,
        bvid: String?,
        roomId: Long?,
        fromDeviceId: String,
    ): TakeoverOutcome {
        if (bvid.isNullOrBlank() && roomId == null) {
            return TakeoverOutcome(false, message = "缺少 bvid / room_id")
        }
        val body = JSONObject().apply {
            if (!bvid.isNullOrBlank()) put("bvid", bvid)
            if (roomId != null) put("room_id", roomId)
            put("from_device_id", fromDeviceId)
            put("from", fromDeviceId)
        }.toString()
        val (code, text) = try {
            request("POST", url(base, "/flow/takeover"), token, body, null)
        } catch (t: Throwable) {
            return TakeoverOutcome(false, message = t.message ?: t.javaClass.simpleName)
        }
        val root = envelope(text)
        if (code !in 200..299 || root?.optInt("code", 0) != 200) {
            val msg = root?.optString("message", "").orEmpty().ifBlank { "HTTP $code" }
            return TakeoverOutcome(false, message = msg)
        }
        val data = root.optJSONObject("data") ?: return TakeoverOutcome(false, message = "bad envelope")
        val status = data.optString("status", "done")
        val matched = data.optInt("matched", 0)
        return TakeoverOutcome(
            ok = true,
            pending = status == "pending",
            matched = matched,
            message = if (status == "pending") "已请求对方确认" else "已通知源端",
        )
    }

    /** 同意公用设备的接管请求（由播放方本机调用）。 */
    fun approveTakeover(base: String, token: String, id: Long): Boolean =
        decideTakeover(base, token, id, true)

    /** 拒绝公用设备的接管请求。 */
    fun rejectTakeover(base: String, token: String, id: Long): Boolean =
        decideTakeover(base, token, id, false)

    private fun decideTakeover(base: String, token: String, id: Long, approve: Boolean): Boolean {
        val action = if (approve) "approve" else "reject"
        return try {
            val (code, text) = request(
                "POST",
                url(base, "/flow/takeovers/$id/$action"),
                token,
                "{}",
                null,
            )
            val root = envelope(text)
            code in 200..299 && root?.optInt("code", 0) == 200
        } catch (t: Throwable) {
            false
        }
    }

    /** 从后端删除本机登记（连带状态与命令）；之后需要重新注册。 */
    fun deleteDevice(base: String, token: String, deviceId: String): Boolean {
        return try {
            val encoded = java.net.URLEncoder.encode(deviceId, "UTF-8")
            val (code, text) = request("DELETE", url(base, "/flow/devices/$encoded"), token, null, null)
            val root = envelope(text)
            code in 200..299 && root?.optInt("code", 0) == 200
        } catch (t: Throwable) {
            false
        }
    }

    fun health(base: String): Boolean = try {
        val (code, text) = request("GET", base.trimEnd('/') + "/healthz", null, null, null)
        code in 200..299 && text.contains("\"ok\":true")
    } catch (t: Throwable) {
        false
    }

    fun localAddresses(): List<String> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif -> nif.inetAddresses.toList() }
            .filter { it is java.net.Inet4Address && !it.isLoopbackAddress }
            .mapNotNull { it.hostAddress }
    } catch (t: Throwable) {
        emptyList()
    }

    // ── HTTP ─────────────────────────────────────────────────

    private fun request(
        method: String,
        url: String,
        token: String?,
        body: String?,
        registerSecret: String?,
    ): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.setRequestProperty("Accept", "application/json")
        if (!token.isNullOrBlank()) conn.setRequestProperty("X-Device-Token", token)
        if (!registerSecret.isNullOrBlank()) conn.setRequestProperty("X-Register-Secret", registerSecret)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun envelope(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (t: Throwable) {
        null
    }

    private fun envelopeData(text: String): JSONObject? {
        val root = envelope(text) ?: return null
        if (root.optInt("code", 0) != 200) return null
        return root.optJSONObject("data")
    }

    private fun envelopeMessage(text: String): String? =
        envelope(text)?.optString("message")?.takeIf { it.isNotBlank() }
}