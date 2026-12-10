package com.shizuku.openflow.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.bili.BiliAdapter
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.net.StateClient
import com.shizuku.openflow.restore.RestoreEngine
import com.shizuku.openflow.service.FlowService
import com.shizuku.openflow.ui.pages.DiagnosticsPage
import com.shizuku.openflow.ui.pages.SessionPage
import com.shizuku.openflow.ui.pages.SettingsPage
import com.shizuku.openflow.ui.pages.TakeoverPage
import com.shizuku.openflow.widget.FlowWidget
import com.shizuku.openflow.ui.theme.FlowBgBottom
import com.shizuku.openflow.ui.theme.FlowBgMid
import com.shizuku.openflow.ui.theme.FlowBgTop
import com.shizuku.openflow.ui.theme.FlowBlue
import com.shizuku.openflow.ui.theme.FlowBlueSoft
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate500
import com.shizuku.openflow.ui.theme.Slate900
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val label: String, val icon: ImageVector) {
    Takeover("接续", Icons.Filled.PlayArrow),
    Session("本机", Icons.AutoMirrored.Filled.List),
    Diagnostics("诊断", Icons.Filled.Info),
    Settings("设置", Icons.Filled.Settings),
}

@Composable
fun HomeScreen(
    onRequestNotiPermission: () -> Unit,
    onOpenNotiSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenUsageSettings: () -> Unit = {},
    onRestartOnboarding: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val state by CaptureEngine.state.collectAsState()
    val logs by CaptureEngine.logs.collectAsState()
    val running by CaptureEngine.running.collectAsState()
    val selfCheck by CaptureEngine.selfCheck.collectAsState()
    val lastUpload by CaptureEngine.lastUpload.collectAsState()
    val candidates by CaptureEngine.candidates.collectAsState()
    val diagnostics by CaptureEngine.diagnostics.collectAsState()
    val restoreStatus by RestoreEngine.status.collectAsState()
    val restoreBusy by RestoreEngine.busy.collectAsState()
    val pendingTakeovers by CaptureEngine.pending.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var showBiliLogin by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            tick += 1
        }
    }

    // 看门狗：服务被系统杀掉 / 采样卡死时自动拉起，避免「本机显示正常但不再上报」
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            if (!AppPrefs.autoStart(ctx)) continue
            val age = CaptureEngine.lastSampleAgeSec()
            val runningNow = CaptureEngine.running.value
            when {
                !FlowService.alive && !runningNow -> {
                    CaptureEngine.log("检测到采集服务未运行，自动拉起")
                    FlowService.start(ctx)
                }
                runningNow && age > 20L -> {
                    CaptureEngine.log("采集已 ${age}s 没有采样，重启采集")
                    CaptureEngine.stop()
                    FlowService.start(ctx)
                }
            }
        }
    }

    val nlsEnabled = remember(tick) { isNotificationAccessEnabled(ctx) }
    val batteryFree = remember(tick) { isIgnoringBattery(ctx) }
    val biliVersion = remember(tick) { BiliAdapter.versionName(ctx) }

    var remotes by remember { mutableStateOf<List<FlowState>>(emptyList()) }
    var remoteErr by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            val base = AppPrefs.backendUrl(ctx)
            val token = AppPrefs.deviceToken(ctx)
            val fetched = if (base.isNotBlank() && token.isNotBlank()) {
                withContext(Dispatchers.IO) { StateClient.listDevices(base, token) }
            } else {
                emptyList()
            }
            remotes = fetched
            FlowWidget.push(ctx, fetched)
            remoteErr = when {
                base.isBlank() -> "未配置后端地址"
                token.isBlank() -> "设备未注册"
                fetched.isEmpty() -> "后端可达，但暂无设备上报"
                else -> null
            }
            delay(2000)
        }
    }

    var tab by remember { mutableStateOf(Tab.Takeover) }

    // 本机能否参与流转：绑定账号 or 被标成公用设备；null = 还没确认（后端不可达/未注册）
    val bound: Boolean? = remember(remotes) {
        remotes.firstOrNull { it.deviceId == AppPrefs.deviceId(ctx) }
            ?.let { it.bound || it.shared }
    }

    // 直播房间号反查失败时，让用户手输房间号接管
    var askRoomFor by remember { mutableStateOf<FlowState?>(null) }
    var roomText by remember { mutableStateOf("") }
    val asking = askRoomFor
    if (asking != null) {
        AlertDialog(
            onDismissRequest = { if (!restoreBusy) askRoomFor = null },
            containerColor = Color.White,
            shape = RoundedCornerShape(14.dp),
            title = { Text("输入直播间房间号", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Slate900) },
            text = {
                Column {
                    Text(
                        "没能从播放信息里反查到房间号（UP：${asking.partName ?: "-"}）。" +
                            "在 B 站直播间地址里能看到，例如 live.bilibili.com/27015352。",
                        fontSize = 12.sp,
                        color = Slate500,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = roomText,
                        onValueChange = { input -> roomText = input.filter { it.isDigit() }.take(10) },
                        label = { Text("房间号") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val room = roomText.toLongOrNull()
                        if (room == null || room <= 0) return@TextButton
                        askRoomFor = null
                        scope.launch { RestoreEngine.takeOverLiveRoom(ctx, room) }
                    }
                ) { Text("接管", color = FlowBlue, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { askRoomFor = null }) { Text("取消", color = Slate400) }
            },
        )
    }

    val incoming = pendingTakeovers.firstOrNull()
    if (showBiliLogin) {
        BiliLoginDialog { ok ->
            showBiliLogin = false
            tick += 1
            if (ok) {
                Toast.makeText(ctx, "B 站登录成功", Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (incoming != null) {
        AlertDialog(
            onDismissRequest = { /* 必须明确同意或拒绝 */ },
            containerColor = Color.White,
            shape = RoundedCornerShape(14.dp),
            title = { Text("公用设备请求接续", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Slate900) },
            text = {
                Text(
                    "「${incoming.fromDeviceId.ifBlank { "公用设备" }}」想接续你正在播放的内容" +
                        (if (incoming.bvid.isNotBlank()) "（${incoming.bvid}）" else "") +
                        "。\n\n同意后会暂停本机播放，把进度交给对方；拒绝则什么都不发生。",
                    fontSize = 13.sp,
                    color = Slate500,
                )
            },
            confirmButton = {
                TextButton(onClick = { CaptureEngine.resolvePending(ctx, incoming, true) }) {
                    Text("同意", color = FlowBlue, fontWeight = FontWeight.Medium)
                }
            },
            dismissButton = {
                TextButton(onClick = { CaptureEngine.resolvePending(ctx, incoming, false) }) {
                    Text("拒绝", color = Slate400)
                }
            },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(FlowBgTop, FlowBgMid, FlowBgBottom)
                )
            )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = Color.White.copy(alpha = 0.7f))
                    NavigationBar(
                        containerColor = Color.White.copy(alpha = 0.78f),
                        tonalElevation = 0.dp,
                    ) {
                        Tab.entries.forEach { item ->
                            NavigationBarItem(
                                selected = tab == item,
                                onClick = { tab = item },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = FlowBlue,
                                    selectedTextColor = FlowBlue,
                                    indicatorColor = FlowBlueSoft,
                                    unselectedIconColor = Slate400,
                                    unselectedTextColor = Slate400,
                                ),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                when (tab) {
                    Tab.Takeover -> TakeoverPage(
                        remotes = remotes,
                        error = remoteErr,
                        restoreStatus = restoreStatus,
                        restoreBusy = restoreBusy,
                        onTakeOver = { st -> scope.launch { RestoreEngine.takeOver(ctx, st) } },
                        onWeb = { st ->
                            when {
                                st.live && st.roomId != null ->
                                    RestoreEngine.openLiveWeb(ctx, st.roomId)
                                st.bvid.isNullOrBlank() ->
                                    Toast.makeText(ctx, "缺少 BV，无法打开", Toast.LENGTH_SHORT).show()
                                else ->
                                    RestoreEngine.openWeb(ctx, st.bvid, st.p, st.positionSecAt().toLong())
                            }
                        },
                        onCopy = { st ->
                            when {
                                st.live && st.roomId != null ->
                                    copyText(ctx, RestoreEngine.liveUrl(st.roomId))
                                st.bvid.isNullOrBlank() ->
                                    Toast.makeText(ctx, "缺少 BV，无法复制", Toast.LENGTH_SHORT).show()
                                else ->
                                    copyText(ctx, RestoreEngine.webUrl(st.bvid, st.p, st.positionSecAt().toLong()))
                            }
                        },
                        onAskRoom = { st ->
                            askRoomFor = st
                            roomText = ""
                        },
                        notiGranted = nlsEnabled,
                        onOpenNotiSettings = onOpenNotiSettings,
                        bound = bound,
                        onOpenSettings = { tab = Tab.Settings },
                    )

                    Tab.Session -> SessionPage(
                        state = state,
                        candidates = candidates,
                        onUseCandidate = { c ->
                            val cur = state
                            if (cur?.title != null) {
                                CaptureEngine.applyManual(ctx, cur.title, cur.durSec, c.bvid)
                                Toast.makeText(ctx, "已记住 ${c.bvid}", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )

                    Tab.Diagnostics -> DiagnosticsPage(
                        selfCheck = selfCheck,
                        diagnostics = diagnostics,
                        logs = logs,
                    )

                    Tab.Settings -> SettingsPage(
                        running = running,
                        nlsEnabled = nlsEnabled,
                        batteryFree = batteryFree,
                        biliVersion = biliVersion,
                        lastUpload = lastUpload,
                        sampleAgeSec = remember(tick) { CaptureEngine.lastSampleAgeSec() },
                        biliLoggedIn = remember(tick) { com.shizuku.openflow.net.BiliAuth.loggedIn(ctx) },
                        biliUid = remember(tick) { com.shizuku.openflow.net.BiliAuth.uid(ctx) },
                        usageAccess = remember(tick) {
                            com.shizuku.openflow.capture.PageStateProbe.hasPermission(ctx)
                        },
                        bound = bound,
                        onOpenUsageSettings = onOpenUsageSettings,
                        onBiliLogin = { showBiliLogin = true },
                        onBiliLogout = {
                            com.shizuku.openflow.net.BiliAuth.clear(ctx)
                            CaptureEngine.log("已退出 B 站登录")
                            tick += 1
                        },
                        onToggleCapture = {
                            if (running) {
                                AppPrefs.setAutoStart(ctx, false)
                                FlowService.stop(ctx)
                            } else {
                                onRequestNotiPermission()
                                AppPrefs.setAutoStart(ctx, true)
                                FlowService.start(ctx)
                            }
                        },
                        onOpenNotiSettings = onOpenNotiSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                        onRestartOnboarding = onRestartOnboarding,
                    )
                }
            }
        }
    }
}