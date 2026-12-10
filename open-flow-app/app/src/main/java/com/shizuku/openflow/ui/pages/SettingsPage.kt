package com.shizuku.openflow.ui.pages

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.capture.PlaybackBridge
import com.shizuku.openflow.net.StateClient
import com.shizuku.openflow.ui.BadColor
import com.shizuku.openflow.ui.ChipTone
import com.shizuku.openflow.ui.DimColor
import com.shizuku.openflow.ui.FlowPrimaryButton
import com.shizuku.openflow.ui.FlowSecondaryButton
import com.shizuku.openflow.ui.HintText
import com.shizuku.openflow.ui.KeyValueRow
import com.shizuku.openflow.ui.OkColor
import com.shizuku.openflow.ui.SectionCard
import com.shizuku.openflow.ui.StatusChip
import com.shizuku.openflow.ui.StatusRow
import com.shizuku.openflow.ui.copyText
import com.shizuku.openflow.ui.theme.FlowBlue
import com.shizuku.openflow.ui.theme.Slate100
import com.shizuku.openflow.ui.theme.Slate200
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate500
import com.shizuku.openflow.ui.theme.Slate900
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 第四页：后端、设备注册、匹配码、权限与采集开关。 */
@Composable
fun SettingsPage(
    running: Boolean,
    nlsEnabled: Boolean,
    batteryFree: Boolean,
    biliVersion: String,
    lastUpload: String,
    sampleAgeSec: Long = -1L,
    biliLoggedIn: Boolean = false,
    biliUid: String? = null,
    usageAccess: Boolean = false,
    bound: Boolean? = null,
    onBiliLogin: () -> Unit = {},
    onBiliLogout: () -> Unit = {},
    onOpenUsageSettings: () -> Unit = {},
    onToggleCapture: () -> Unit,
    onOpenNotiSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onRestartOnboarding: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var backendUrl by remember { mutableStateOf(AppPrefs.backendUrl(ctx)) }
    var secret by remember { mutableStateOf(AppPrefs.registerSecret(ctx)) }
    var token by remember { mutableStateOf(AppPrefs.deviceToken(ctx)) }
    var autoPause by remember { mutableStateOf(AppPrefs.autoPause(ctx)) }
    var registering by remember { mutableStateOf(false) }

    var pairCode by remember { mutableStateOf("") }
    var pairMsg by remember { mutableStateOf("") }
    var pairOk by remember { mutableStateOf(false) }
    var pairBusy by remember { mutableStateOf(false) }

    var confirmDelete by remember { mutableStateOf(false) }
    var deleteBusy by remember { mutableStateOf(false) }
    var deleteMsg by remember { mutableStateOf("") }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = FlowBlue,
        unfocusedBorderColor = Slate200,
        focusedContainerColor = Color.White,
        unfocusedContainerColor = Color.White.copy(alpha = 0.75f),
        focusedTextColor = Slate900,
        unfocusedTextColor = Slate900,
        focusedLabelColor = FlowBlue,
        unfocusedLabelColor = Slate400,
        cursorColor = FlowBlue,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("设置", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Text("后端地址、设备身份、匹配码与采集权限。", fontSize = 12.sp, color = DimColor)

        SectionCard("后端（open-flow-server）") {
            OutlinedTextField(
                value = backendUrl,
                onValueChange = {
                    backendUrl = it
                    AppPrefs.setBackendUrl(ctx, it)
                },
                label = { Text("后端地址（host:port）", fontSize = 11.sp) },
                placeholder = { Text("http://192.168.8.10:3322", fontSize = 13.sp, color = Slate400) },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = secret,
                onValueChange = {
                    secret = it
                    AppPrefs.setRegisterSecret(ctx, it)
                },
                label = { Text("注册口令 X-Register-Secret（没配就留空）", fontSize = 11.sp) },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))
            KeyValueRow("设备 ID", AppPrefs.deviceId(ctx), mono = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("设备 token", fontSize = 12.sp, color = Slate400, modifier = Modifier.width(96.dp))
                Text(
                    if (token.isBlank()) "未注册" else "${token.take(12)}…",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (token.isBlank()) BadColor else OkColor,
                    modifier = Modifier.weight(1f),
                )
                StatusChip(
                    text = if (token.isBlank()) "未注册" else "已注册",
                    tone = if (token.isBlank()) ChipTone.Danger else ChipTone.Success,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowPrimaryButton(
                    text = when {
                        registering -> "注册中…"
                        token.isBlank() -> "注册设备"
                        else -> "重新注册"
                    },
                    onClick = {
                        if (registering) return@FlowPrimaryButton
                        registering = true
                        scope.launch {
                            val base = AppPrefs.backendUrl(ctx)
                            if (base.isBlank()) {
                                Toast.makeText(ctx, "先填后端地址", Toast.LENGTH_SHORT).show()
                                registering = false
                                return@launch
                            }
                            val reg = withContext(Dispatchers.IO) {
                                StateClient.register(
                                    base = base,
                                    deviceId = AppPrefs.deviceId(ctx),
                                    name = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                                    model = Build.MODEL ?: "android",
                                    secret = AppPrefs.registerSecret(ctx),
                                )
                            }
                            if (reg == null) {
                                Toast.makeText(ctx, "注册失败：检查地址 / 口令 / 后端日志", Toast.LENGTH_LONG).show()
                            } else {
                                AppPrefs.setDeviceToken(ctx, reg.token)
                                token = reg.token
                                Toast.makeText(ctx, "注册成功", Toast.LENGTH_SHORT).show()
                            }
                            registering = false
                        }
                    },
                    enabled = !registering,
                    modifier = Modifier.weight(1f),
                )
                FlowSecondaryButton(
                    text = "复制 token",
                    onClick = { if (token.isNotBlank()) copyText(ctx, token) },
                    enabled = token.isNotBlank(),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            HintText("上报：$lastUpload")
        }

        SectionCard("设备匹配（必需）") {
            HintText(
                "在网页「设备匹配」页生成 6 位匹配码，在这里输入即可把本机绑定到你的后台账号（5 分钟内有效）。" +
                    "服务端只让同账号设备（和公用设备）互相可见——没绑定就既看不到别人，也不会被别人看到，接续功能不可用。"
            )
            Spacer(Modifier.height(6.dp))
            StatusRow(
                "绑定状态",
                when (bound) {
                    true -> "已绑定到后台账号"
                    false -> "未绑定（无法跨设备接续）"
                    else -> "未确认（后端不可达或未注册）"
                },
                bound == true,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = pairCode,
                onValueChange = { input ->
                    pairCode = input.uppercase().filter { it.isLetterOrDigit() }.take(6)
                },
                label = { Text("匹配码", fontSize = 11.sp) },
                placeholder = { Text("例如 K2XC5S", fontSize = 13.sp, color = Slate400) },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowPrimaryButton(
                text = if (pairBusy) "绑定中…" else "绑定设备",
                onClick = {
                    if (pairBusy) return@FlowPrimaryButton
                    pairBusy = true
                    pairMsg = ""
                    scope.launch {
                        val base = AppPrefs.backendUrl(ctx)
                        val tk = AppPrefs.deviceToken(ctx)
                        if (base.isBlank() || tk.isBlank()) {
                            pairOk = false
                            pairMsg = "先在后端卡片里完成设备注册"
                            pairBusy = false
                            return@launch
                        }
                        val res = withContext(Dispatchers.IO) {
                            StateClient.claimPairing(base, tk, pairCode)
                        }
                        pairOk = res.ok
                        pairMsg = if (res.ok) {
                            "匹配成功，已绑定到后台账号（设备 ${res.deviceId ?: AppPrefs.deviceId(ctx)}）"
                        } else {
                            res.message
                        }
                        if (res.ok) pairCode = ""
                        pairBusy = false
                    }
                },
                enabled = !pairBusy && token.isNotBlank() && pairCode.length >= 4,
                modifier = Modifier.fillMaxWidth(),
            )
            if (pairMsg.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(pairMsg, fontSize = 12.sp, color = if (pairOk) OkColor else BadColor)
            }
        }

        SectionCard("页面识别（使用情况访问）") {
            StatusRow("使用情况访问", if (usageAccess) "已授权" else "未授权（影响页面类型判断）", usageAccess)
            Spacer(Modifier.height(4.dp))
            HintText(
                "有了这个权限，才能判断 B 站当前是「直播间 / 视频 / 浏览页」：" +
                    "直播间优先用观看历史拿房间号，视频页优先用播放会话拿进度。" +
                    "没授权时退回旧逻辑（有会话按会话，直播常拿不到房间号）。"
            )
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = "去授权",
                onClick = onOpenUsageSettings,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SectionCard("B 站登录（补全直播 · 可选）") {
            StatusRow(
                "登录状态",
                when {
                    biliLoggedIn && !biliUid.isNullOrBlank() -> "已登录 · UID $biliUid"
                    biliLoggedIn -> "已登录"
                    else -> "未登录"
                },
                biliLoggedIn,
            )
            Spacer(Modifier.height(4.dp))
            HintText(
                "登录后只用来读「观看历史」：你在手机上打开直播间时，历史里会出现" +
                    "「直播间标题 + 房间号」，我们据此把 room_id 补进上报（confidence=live-history）。" +
                    "cookie 用系统 Keystore 加密后存本机，不上传、不作他用。"
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowSecondaryButton(
                    text = if (biliLoggedIn) "重新登录" else "登录 B 站",
                    onClick = onBiliLogin,
                    modifier = Modifier.weight(1f),
                )
                if (biliLoggedIn) {
                    FlowSecondaryButton(
                        text = "退出登录",
                        onClick = onBiliLogout,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SectionCard("采集") {
            StatusRow("采集服务", if (running) "运行中" else "已停止", running)
            StatusRow(
                "最后采样",
                when {
                    sampleAgeSec < 0 -> "未开始"
                    sampleAgeSec <= 15 -> "${sampleAgeSec}s 前"
                    else -> "${sampleAgeSec}s 前（可能卡住）"
                },
                sampleAgeSec in 0..15,
            )
            StatusRow("通知使用权", if (nlsEnabled) "已授权" else "未授权（必需）", nlsEnabled)
            StatusRow("电池优化白名单", if (batteryFree) "已豁免" else "未豁免（国产 ROM 建议加）", batteryFree)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("B 站版本", fontSize = 12.sp, color = Slate500, modifier = Modifier.weight(1f))
                StatusChip(
                    text = biliVersion,
                    tone = if (biliVersion == "未安装") ChipTone.Danger else ChipTone.Neutral,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowPrimaryButton(
                    text = if (running) "停止采集" else "开始采集",
                    onClick = onToggleCapture,
                    modifier = Modifier.weight(1f),
                )
                FlowSecondaryButton(
                    text = "通知使用权",
                    onClick = onOpenNotiSettings,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = "加电池优化白名单",
                onClick = onOpenBatterySettings,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = "重连通知监听",
                onClick = {
                    val ok = PlaybackBridge.rebind(ctx)
                    Toast.makeText(
                        ctx,
                        if (ok) "已请求重新绑定通知监听" else "重绑失败，请在系统设置里重新授权",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("接管成功后暂停源端", fontSize = 13.sp, color = Slate900, modifier = Modifier.weight(1f))
                Switch(
                    checked = autoPause,
                    onCheckedChange = {
                        autoPause = it
                        AppPrefs.setAutoPause(ctx, it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = FlowBlue,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Slate200,
                    ),
                )
            }
        }

        SectionCard("参数") {
            KeyValueRow("采样间隔", "${AppPrefs.sampleMs(ctx)} ms", mono = true)
            KeyValueRow("上报间隔", "${AppPrefs.uploadMs(ctx)} ms", mono = true)
            KeyValueRow("过期判定", "20 s", mono = true)
            Spacer(Modifier.height(4.dp))
            HintText("改后端端口/口令后无需重装，点「重新注册」即可。")
        }

        SectionCard("初次引导") {
            HintText("重新走一遍启动向导：后端地址、设备注册、系统权限、账号绑定与 B 站登录，一次配完。")
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = "重新运行初次引导",
                onClick = onRestartOnboarding,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SectionCard("危险操作") {
            HintText("从后端删除本机登记，会清掉播放状态与待执行命令；之后需要重新注册。")
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = if (deleteBusy) "删除中…" else "从后端删除本机设备",
                onClick = { confirmDelete = true },
                enabled = token.isNotBlank() && !deleteBusy,
                modifier = Modifier.fillMaxWidth(),
            )
            if (deleteMsg.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(deleteMsg, fontSize = 12.sp, color = Slate500)
            }
        }

        Spacer(Modifier.height(4.dp))
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!deleteBusy) confirmDelete = false },
            containerColor = Color.White,
            shape = RoundedCornerShape(14.dp),
            title = { Text("删除本机设备？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Slate900) },
            text = {
                Text(
                    "会清掉后端为 ${AppPrefs.deviceId(ctx)} 保存的状态与待执行命令，" +
                        "本机 token 随之失效；之后需要重新「注册设备」。\n\n匹配码绑定关系也会一并丢失。",
                    fontSize = 13.sp,
                    color = Slate500,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (deleteBusy) return@TextButton
                        deleteBusy = true
                        scope.launch {
                            val base = AppPrefs.backendUrl(ctx)
                            val tk = AppPrefs.deviceToken(ctx)
                            val ok = withContext(Dispatchers.IO) {
                                StateClient.deleteDevice(base, tk, AppPrefs.deviceId(ctx))
                            }
                            deleteBusy = false
                            confirmDelete = false
                            if (ok) {
                                AppPrefs.clearDeviceToken(ctx)
                                token = ""
                                deleteMsg = "已删除，需要时重新注册即可"
                            } else {
                                deleteMsg = "删除失败：检查后端地址或稍后重试"
                            }
                        }
                    }
                ) { Text("删除", color = BadColor, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消", color = Slate400) }
            },
        )
    }
}