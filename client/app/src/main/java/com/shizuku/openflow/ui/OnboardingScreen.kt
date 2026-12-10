package com.shizuku.openflow.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.R
import com.shizuku.openflow.capture.PageStateProbe
import com.shizuku.openflow.bili.BiliAuth
import com.shizuku.openflow.net.StateClient
import com.shizuku.openflow.service.FlowService
import com.shizuku.openflow.ui.theme.FlowBgBottom
import com.shizuku.openflow.ui.theme.FlowBgMid
import com.shizuku.openflow.ui.theme.FlowBgTop
import com.shizuku.openflow.ui.theme.FlowBlue
import com.shizuku.openflow.ui.theme.Slate200
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate500
import com.shizuku.openflow.ui.theme.Slate900
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 初次启动引导：把「后端 / 绑定账号 / 系统权限 / B 站登录」一次配完。
 *
 * 必需性（服务端强制的可见范围决定的）：
 *   - 后端地址 + 设备注册：没有 token 就什么都发不出去
 *   - 绑定后台账号（6 位匹配码）：`/devices` 对设备 token 的过滤是
 *     「自己 or 公用 or 同账号」，没绑定时 user_id 为 NULL，
 *     两台设备互相看不见 → 跨设备接续根本用不了，所以是必需
 *   - 通知使用权：读 MediaSession 的唯一入口，必需
 *   - B 站登录 / 电池白名单 / 使用情况访问：增强项，可跳过
 *     （B 站登录用来读观看历史，把直播间 room_id 补进上报，属于补全直播流转）
 */
private const val STEP_COUNT = 6

private const val STEP_WELCOME = 0
private const val STEP_BACKEND = 1
private const val STEP_ACCOUNT = 2
private const val STEP_PERMISSION = 3
private const val STEP_BILI = 4
private const val STEP_DONE = 5

@Composable
fun OnboardingScreen(
    onRequestNotiPermission: () -> Unit = {},
    onOpenNotiSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenUsageSettings: () -> Unit,
    onFinish: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(STEP_WELCOME) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1200)
            tick += 1
        }
    }

    // ── 后端 ──
    var backendUrl by remember { mutableStateOf(AppPrefs.backendUrl(ctx)) }
    var secret by remember { mutableStateOf(AppPrefs.registerSecret(ctx)) }
    var token by remember { mutableStateOf(AppPrefs.deviceToken(ctx)) }
    var regBusy by remember { mutableStateOf(false) }
    var regMsg by remember { mutableStateOf("") }
    var regOk by remember { mutableStateOf(false) }

    // ── 绑定账号 ──
    var bound by remember { mutableStateOf<Boolean?>(null) }
    var pairCode by remember { mutableStateOf("") }
    var pairBusy by remember { mutableStateOf(false) }
    var pairMsg by remember { mutableStateOf("") }
    var pairOk by remember { mutableStateOf(false) }

    var showBiliLogin by remember { mutableStateOf(false) }
    var confirmSkip by remember { mutableStateOf(false) }

    suspend fun queryBound(): Boolean? = withContext(Dispatchers.IO) {
        val base = AppPrefs.backendUrl(ctx)
        val tk = AppPrefs.deviceToken(ctx)
        if (base.isBlank() || tk.isBlank()) return@withContext null
        val list = StateClient.listDevices(base, tk)
        val self = list.firstOrNull { it.deviceId == AppPrefs.deviceId(ctx) }
            ?: return@withContext null
        // 公用设备（管理员打标）即使没绑账号也能参与流转
        self.bound || self.shared
    }

    // 进入「绑定账号」这一步时回读一次真实归属，别只信本地标记
    LaunchedEffect(step) {
        if (step == STEP_ACCOUNT) bound = queryBound()
    }

    val nlsEnabled = remember(tick, step) { isNotificationAccessEnabled(ctx) }
    val batteryFree = remember(tick, step) { isIgnoringBattery(ctx) }
    val usageAccess = remember(tick, step) { PageStateProbe.hasPermission(ctx) }
    val biliLoggedIn = remember(tick, step) { BiliAuth.loggedIn(ctx) }
    val biliUid = remember(tick, step) { BiliAuth.uid(ctx) }

    fun finish(skip: Boolean) {
        AppPrefs.setOnboarded(ctx, true)
        if (!skip && token.isNotBlank()) {
            AppPrefs.setAutoStart(ctx, true)
            FlowService.start(ctx)
        }
        onFinish()
    }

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

    val titles = listOf(
        "欢迎使用 OpenFlow" to "把 B 站的播放进度从一台设备交到另一台。纯 MediaSession 采集，不注入、不 root、不装证书。",
        "连接后端（必需）" to "填 open-flow-server 的地址并注册本机。没有后端就只能本机播放，无法跨设备接续。",
        "绑定后台账号（必需）" to "服务端只把「同一个账号的设备 + 公用设备」互相可见。不绑定，两台手机就永远看不见对方。",
        "系统权限" to "通知使用权是必需的（读 B 站播放会话）；电池白名单与使用情况访问能让采集更稳、直播房间号更准。",
        "B 站登录（可选）" to "只用来补全直播流转：登录后读「观看历史」拿直播间房间号，不用手填。",
        "配置完成" to "开始采集后，只要 B 站在播放，其他设备就会在接续页看到卡片，点一下接管。",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.horizontalGradient(listOf(FlowBgTop, FlowBgMid, FlowBgBottom))),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 30.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.logo),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("OpenFlow", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = FlowBlue)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { confirmSkip = true }) {
                        Text("跳过", fontSize = 12.sp, color = Slate400)
                    }
                }
                Spacer(Modifier.height(4.dp))
                StepDots(step)
                Spacer(Modifier.height(16.dp))
                Text(titles[step].first, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
                Spacer(Modifier.height(8.dp))
                Text(titles[step].second, fontSize = 12.sp, color = Slate500, lineHeight = 19.sp)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (step) {
                    STEP_WELCOME -> WelcomeStep()

                    STEP_BACKEND -> SectionCard("后端与服务") {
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
                            label = { Text("注册口令（后端没配就留空）", fontSize = 11.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        KeyValueRow("设备 ID", AppPrefs.deviceId(ctx), mono = true)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("设备 token", fontSize = 12.sp, color = Slate400, modifier = Modifier.weight(1f))
                            if (token.isBlank()) {
                                StatusChip("未注册", ChipTone.Danger)
                            } else {
                                StatusChip("已注册", ChipTone.Success)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        FlowPrimaryButton(
                            text = when {
                                regBusy -> "连接中…"
                                token.isBlank() -> "测试连接并注册"
                                else -> "重新注册"
                            },
                            onClick = {
                                if (regBusy) return@FlowPrimaryButton
                                regBusy = true
                                regMsg = ""
                                scope.launch {
                                    val base = AppPrefs.backendUrl(ctx)
                                    if (base.isBlank()) {
                                        regOk = false
                                        regMsg = "先填后端地址，例如 http://192.168.8.10:3322"
                                        regBusy = false
                                        return@launch
                                    }
                                    val healthy = withContext(Dispatchers.IO) { StateClient.health(base) }
                                    if (!healthy) {
                                        regOk = false
                                        regMsg = "连不上后端：检查地址、端口、防火墙，以及服务是否已启动"
                                        regBusy = false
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
                                        regOk = false
                                        regMsg = "后端可达，但注册被拒：检查注册口令或后端日志"
                                    } else {
                                        AppPrefs.setDeviceToken(ctx, reg.token)
                                        token = reg.token
                                        regOk = true
                                        regMsg = "注册成功，设备 ${reg.deviceId} 已上线"
                                        bound = null
                                    }
                                    regBusy = false
                                }
                            },
                            enabled = !regBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (regMsg.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(regMsg, fontSize = 12.sp, color = if (regOk) OkColor else BadColor)
                        }
                    }

                    STEP_ACCOUNT -> SectionCard("6 位匹配码") {
                        HintText(
                            "在网页「设备匹配」页点一下生成匹配码（5 分钟内有效），在这里输入即可把本机绑到你的后台账号。" +
                                "服务端只让同账号设备（和公用设备）互相可见——不绑定，两台设备永远看不到对方。"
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
                                        pairMsg = "先回上一步完成设备注册"
                                        pairBusy = false
                                        return@launch
                                    }
                                    val res = withContext(Dispatchers.IO) {
                                        StateClient.claimPairing(base, tk, pairCode)
                                    }
                                    pairOk = res.ok
                                    pairMsg = if (res.ok) "匹配成功，已绑定到后台账号" else res.message
                                    if (res.ok) {
                                        pairCode = ""
                                        bound = true
                                    }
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
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("绑定状态", fontSize = 12.sp, color = Slate500, modifier = Modifier.weight(1f))
                            when (bound) {
                                true -> StatusChip("已绑定", ChipTone.Success)
                                false -> StatusChip("未绑定", ChipTone.Danger)
                                else -> StatusChip(
                                    if (token.isBlank()) "待注册" else "待确认",
                                    ChipTone.Neutral,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        FlowSecondaryButton(
                            text = "刷新绑定状态",
                            onClick = {
                                scope.launch { bound = queryBound() }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (bound == false) {
                            Spacer(Modifier.height(8.dp))
                            GlassCard {
                                Text("还没绑定，现在流转用不了", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = BadColor)
                                Spacer(Modifier.height(4.dp))
                                HintText(
                                    "这台设备在服务端只会出现在自己的列表里，别的设备看不到它，它也看不到别的设备。" +
                                        "绑好之后再点「下一步」。"
                                )
                            }
                        }
                    }

                    STEP_PERMISSION -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionCard("必需") {
                            PermRow(
                                title = "通知使用权",
                                desc = "用来读取 B 站的播放会话（标题、进度、BV）。没有它，视频和直播都读不到。",
                                ok = nlsEnabled,
                                required = true,
                                actionLabel = "去系统设置里勾选 OpenFlow",
                                onAction = onOpenNotiSettings,
                            )
                            Spacer(Modifier.height(4.dp))
                            PermRow(
                                title = "通知权限（Android 13+）",
                                desc = "用于显示「正在采集」的常驻通知与接管确认提醒。拒绝也能跑，只是没有通知。",
                                ok = hasPostNotiPermission(ctx),
                                required = false,
                                actionLabel = "允许通知",
                                onAction = onRequestNotiPermission,
                            )
                        }
                        SectionCard("建议开启") {
                            PermRow(
                                title = "电池优化白名单",
                                desc = "国产 ROM 会杀后台，不加白名单采集容易被系统停掉（表现是对端显示「已离线」）。",
                                ok = batteryFree,
                                required = false,
                                actionLabel = "加白名单",
                                onAction = onOpenBatterySettings,
                            )
                            Spacer(Modifier.height(4.dp))
                            PermRow(
                                title = "使用情况访问",
                                desc = "判断 B 站当前是「直播间 / 视频 / 浏览页」：直播间靠观看历史拿房间号，视频页靠会话拿进度。",
                                ok = usageAccess,
                                required = false,
                                actionLabel = "去授权",
                                onAction = onOpenUsageSettings,
                            )
                        }
                    }

                    STEP_BILI -> SectionCard("B 站登录（可选 · 补全直播）") {
                        StatusRow(
                            "登录状态",
                            when {
                                biliLoggedIn && !biliUid.isNullOrBlank() -> "已登录 · UID $biliUid"
                                biliLoggedIn -> "已登录"
                                else -> "未登录"
                            },
                            biliLoggedIn,
                        )
                        Spacer(Modifier.height(6.dp))
                        HintText(
                            "直播间的 MediaSession 只在切后台/小窗时才出现，所以直播的房间号经常拿不到。" +
                                "登录后我们读「观看历史」，用你在看的那条直播记录补上 room_id —— 直播流转就全靠它（没登录就只能显示「房间未定位」）。"
                        )
                        Spacer(Modifier.height(6.dp))
                        HintText(
                            "cookie 用系统 Keystore 加密存本机，不上传、不作他用。视频流转不需要登录，" +
                                "不登录也照样能接续视频。"
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowSecondaryButton(
                                text = if (biliLoggedIn) "重新登录" else "登录 B 站（扫码）",
                                onClick = { showBiliLogin = true },
                                modifier = Modifier.weight(1f),
                            )
                            if (biliLoggedIn) {
                                FlowSecondaryButton(
                                    text = "退出登录",
                                    onClick = {
                                        BiliAuth.clear(ctx)
                                        tick += 1
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        HintText("登录在下一步之前都可以补，也可以之后从「设置 → B 站登录」再登录。")
                    }

                    else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionCard("配置结果") {
                            StatusRow("后端地址", if (backendUrl.isBlank()) "未配置" else backendUrl, backendUrl.isNotBlank())
                            StatusRow("设备注册", if (token.isBlank()) "未注册" else "已注册", token.isNotBlank())
                            StatusRow(
                                "账号绑定",
                                when (bound) {
                                    true -> "已绑定"
                                    false -> "未绑定（无法流转）"
                                    else -> "未确认"
                                },
                                bound == true,
                            )
                            StatusRow("通知使用权", if (nlsEnabled) "已授权" else "未授权", nlsEnabled)
                            StatusRow("电池白名单", if (batteryFree) "已豁免" else "未豁免", batteryFree)
                            StatusRow("使用情况访问", if (usageAccess) "已授权" else "未授权", usageAccess)
                            StatusRow(
                                "B 站登录",
                                if (biliLoggedIn) "已登录 · 直播可补全" else "未登录 · 直播拿不到房间号",
                                biliLoggedIn,
                            )
                        }
                        when {
                            token.isBlank() -> GlassCard {
                                Text("还差一步：设备未注册", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WarnColor)
                                Spacer(Modifier.height(4.dp))
                                HintText("没有 token 时无法上报状态。点「上一步」回注册，或先跳过、之后从「设置」里补。")
                            }

                            bound != true -> GlassCard {
                                Text("还差一步：没绑定后台账号", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WarnColor)
                                Spacer(Modifier.height(4.dp))
                                HintText(
                                    "现在这台设备在服务端只看得见自己，别的设备看不到它，也就接不了续。" +
                                        "回「绑定后台账号」那步填一次 6 位匹配码即可。"
                                )
                            }

                            else -> GlassCard {
                                Text("准备就绪", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OkColor)
                                Spacer(Modifier.height(4.dp))
                                HintText(
                                    "点「开始使用」会启动采集并跳转首页。之后在 B 站放视频/直播，" +
                                        "另一台设备就能在接续页接管；右上角「设置」里随时能改这些配置。"
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            // 绑账号没完成时不让往下走（跳过仍是出口）
            val nextBlocked = step == STEP_ACCOUNT && bound == false
            if (nextBlocked) {
                Text(
                    "先填匹配码完成绑定，或点右上角「跳过」",
                    fontSize = 11.sp,
                    color = BadColor,
                    modifier = Modifier.padding(horizontal = 22.dp).padding(bottom = 4.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 6.dp, bottom = 26.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    FlowSecondaryButton(
                        text = "上一步",
                        onClick = { step -= 1 },
                        modifier = Modifier.weight(1f),
                    )
                }
                FlowPrimaryButton(
                    text = if (step == STEP_COUNT - 1) "开始使用" else "下一步",
                    onClick = {
                        if (step == STEP_COUNT - 1) finish(false) else step += 1
                    },
                    enabled = !nextBlocked,
                    modifier = Modifier.weight(if (step > 0) 1.4f else 1f),
                )
            }
        }
    }

    if (showBiliLogin) {
        BiliLoginDialog { ok ->
            showBiliLogin = false
            tick += 1
            if (ok) Toast.makeText(ctx, "B 站登录成功", Toast.LENGTH_SHORT).show()
        }
    }

    if (confirmSkip) {
        AlertDialog(
            onDismissRequest = { confirmSkip = false },
            containerColor = Color.White,
            shape = RoundedCornerShape(14.dp),
            title = { Text("跳过引导？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Slate900) },
            text = {
                Text(
                    "跳过后可以直接进首页，但没配的后端/权限不会自动生效。" +
                        if (bound == false) {
                            "\n\n注意：这台设备还没绑定后台账号，跳过之后仍然无法和其他设备流转。"
                        } else {
                            ""
                        } +
                        "\n\n随时可以在「设置 → 初次引导」里重新运行。",
                    fontSize = 13.sp,
                    color = Slate500,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSkip = false
                    finish(true)
                }) { Text("跳过", color = FlowBlue, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSkip = false }) { Text("继续配置", color = Slate400) }
            },
        )
    }
}

@Composable
private fun StepDots(current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(STEP_COUNT) { i ->
            val active = i <= current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(
                        if (active) FlowBlue else Slate200,
                        RoundedCornerShape(50),
                    )
            )
        }
    }
}

@Composable
private fun WelcomeStep() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard {
            Text("接下来要配四件事", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
            Spacer(Modifier.height(8.dp))
            Bullet("1", "连接后端：填地址、注册本机（必需）")
            Bullet("2", "绑定后台账号：填一次 6 位匹配码（必需，不然两台设备互相看不见）")
            Bullet("3", "系统权限：通知使用权（必需）+ 电池白名单 / 使用情况访问（建议）")
            Bullet("4", "B 站登录：补全直播流转（可选）")
        }
        HintText(
            "全部配置都可以之后在「设置」页修改；这个引导也能从设置的「初次引导」重新跑一遍。"
        )
    }
}

@Composable
private fun Bullet(mark: String, text: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            mark,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = FlowBlue,
            maxLines = 1,
            // 序号固定占位 + 基线对齐：它和正文的首行基线对齐，
            // 否则（默认 Top 对齐）正文有 18sp 行高、序号没有，序号会浮高一截
            modifier = Modifier
                .width(20.dp)
                .alignByBaseline(),
        )
        Text(
            text,
            fontSize = 12.sp,
            color = Slate500,
            lineHeight = 18.sp,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
private fun PermRow(
    title: String,
    desc: String,
    ok: Boolean,
    required: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Slate900,
                modifier = Modifier.weight(1f),
            )
            when {
                ok -> StatusChip("已就绪", ChipTone.Success)
                required -> StatusChip("必需", ChipTone.Danger)
                else -> StatusChip("未开启", ChipTone.Warn)
            }
        }
        Spacer(Modifier.height(3.dp))
        HintText(desc)
        if (!ok) {
            Spacer(Modifier.height(6.dp))
            FlowSecondaryButton(
                text = actionLabel,
                onClick = onAction,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Android 13+ 的通知运行时权限；低版本视为已具备。 */
private fun hasPostNotiPermission(ctx: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
}