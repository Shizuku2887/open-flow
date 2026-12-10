package com.shizuku.openflow.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.AppPrefs
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.ui.BadColor
import com.shizuku.openflow.ui.ChipTone
import com.shizuku.openflow.ui.DimColor
import com.shizuku.openflow.ui.FlowPrimaryButton
import com.shizuku.openflow.ui.FlowProgressBar
import com.shizuku.openflow.ui.FlowSecondaryButton
import com.shizuku.openflow.ui.GlassCard
import com.shizuku.openflow.ui.HintText
import com.shizuku.openflow.ui.OkColor
import com.shizuku.openflow.ui.StatusChip
import com.shizuku.openflow.ui.WarnColor
import com.shizuku.openflow.ui.mmss
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate500
import com.shizuku.openflow.ui.theme.Slate900

/**
 * 首页：接续播放。
 * 只关心「别的设备正在放什么，点一下把它接过来」。
 */
@Composable
fun TakeoverPage(
    remotes: List<FlowState>,
    error: String?,
    restoreStatus: String,
    restoreBusy: Boolean,
    onTakeOver: (FlowState) -> Unit,
    onWeb: (FlowState) -> Unit,
    onCopy: (FlowState) -> Unit,
    onAskRoom: (FlowState) -> Unit = {},
    notiGranted: Boolean = true,
    onOpenNotiSettings: () -> Unit = {},
    bound: Boolean? = null,
    onOpenSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val backend = AppPrefs.backendUrl(ctx)
    val token = AppPrefs.deviceToken(ctx)
    val myDevice = AppPrefs.deviceId(ctx)

    // 本机自己的播放不在这里出现：接续是「接别的设备」
    val others = remotes.filter { it.deviceId != myDevice }
    // 既没在播、也没有任何内容信息的设备：不画大卡片，改成一列「在线但未播放」
    val visible = others.filter {
        it.active || it.live ||
            !it.title.isNullOrBlank() || !it.bvid.isNullOrBlank()
    }
    val idle = others.filter { it !in visible }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("接续播放", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Text(
            "别的设备正在放什么，点「接管」就接着看；断线时用浏览器打开兜底。",
            fontSize = 12.sp,
            color = DimColor
        )

        if (!notiGranted) {
            GlassCard {
                Text("通知使用权未授权", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WarnColor)
                Spacer(Modifier.height(4.dp))
                HintText("没有这个权限就读不到 B 站的播放状态（视频和直播都读不到）。去系统设置里勾选 OpenFlow。")
                Spacer(Modifier.height(8.dp))
                FlowSecondaryButton(
                    text = "去授权",
                    onClick = onOpenNotiSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        when {
            backend.isBlank() -> GlassCard {
                Text("还没连后端", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Slate900)
                Spacer(Modifier.height(4.dp))
                HintText("去「设置」填后端地址并注册本机设备。")
            }

            token.isBlank() -> GlassCard {
                Text("设备未注册", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Slate900)
                Spacer(Modifier.height(4.dp))
                HintText("去「设置」点「注册设备」，拿到后端签发的 token 才能收发状态。")
            }

            bound == false -> GlassCard {
                Text("还没绑定后台账号", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WarnColor)
                Spacer(Modifier.height(4.dp))
                HintText(
                    "服务端只让「同账号的设备 + 公用设备」互相可见。没绑定时这台设备只看得见自己，" +
                        "既看不到别人的卡片，也不会出现在别人的接续页里。"
                )
                Spacer(Modifier.height(8.dp))
                FlowSecondaryButton(
                    text = "去「设置 → 设备匹配」绑定",
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            others.isEmpty() -> GlassCard {
                Text("暂无可接续的设备", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Slate900)
                Spacer(Modifier.height(4.dp))
                HintText(
                    if (remotes.isNotEmpty()) {
                        "目前只有本机在播放。要接着看就在「本机」页复制续播链接；换台设备打开 App 也能在这里接管。"
                    } else {
                        error ?: "后端可达，但没有设备在播放。让另一台手机开「开始采集」并放个视频，这里就会出现卡片。"
                    }
                )
            }

            else -> {
                visible.forEach { st ->
                    RemoteCard(
                        st = st,
                        busy = restoreBusy,
                        onTakeOver = { onTakeOver(st) },
                        onWeb = { onWeb(st) },
                        onCopy = { onCopy(st) },
                        onAskRoom = { onAskRoom(st) },
                    )
                }
                if (idle.isNotEmpty()) {
                    IdleDevicesCard(idle)
                }
            }
        }

        if (restoreStatus != "待命") {
            GlassCard {
                Text("接管状态", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Slate900)
                Spacer(Modifier.height(4.dp))
                HintText(restoreStatus)
            }
        }

        HintText("自动暂停：接管成功后后端会给源端排一条 pause。直播没有进度可迁移。")
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun IdleDevicesCard(idle: List<FlowState>) {
    GlassCard {
        Text("其他在线设备", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Spacer(Modifier.height(2.dp))
        HintText("这些设备在线上，但没有检测到播放内容（B 站未播放，或拿不到会话）。")
        Spacer(Modifier.height(8.dp))
        idle.forEach { st ->
            val age = (System.currentTimeMillis() / 1000.0 - st.ts).toLong()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(st.deviceId, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Slate900)
                    Text(
                        if (age > 20) "可能离线 · ${age}s 前" else "${age}s 前上报",
                        fontSize = 10.sp,
                        color = Slate400,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StatusChip("未在播放", ChipTone.Neutral)
            }
        }
    }
}

@Composable
private fun RemoteCard(
    st: FlowState,
    busy: Boolean,
    onTakeOver: () -> Unit,
    onWeb: () -> Unit,
    onCopy: () -> Unit,
    onAskRoom: () -> Unit,
) {
    val age = (System.currentTimeMillis() / 1000.0 - st.ts).toLong()
    val stale = age > 20
    val offline = age > 60 && !st.isPlaying
    val pos = st.positionSecAt().toLong()
    val fraction = if (st.durSec > 0) (pos.toFloat() / st.durSec.toFloat()) else 0f
    val isLive = st.live
    val canOpen = !st.bvid.isNullOrBlank() || (st.live && st.roomId != null)
    val needsRoom = st.live && st.roomId == null

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    st.title ?: st.bvid ?: "(无标题)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Slate900,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                HintText(st.deviceId)
            }
            Spacer(Modifier.width(8.dp))
            when {
                offline -> StatusChip("已离线", ChipTone.Warn)
                isLive -> StatusChip(
                    text = if (st.isPlaying) "直播中" else "直播 · 未播放",
                    tone = ChipTone.Info,
                )
                st.isPlaying -> StatusChip("播放中 ×${st.speed}", ChipTone.Success)
                st.playState == 2 -> StatusChip("已暂停", ChipTone.Neutral)
                else -> StatusChip("未在播放", ChipTone.Neutral)
            }
        }

        if (!st.partName.isNullOrBlank() && st.partName != st.title) {
            Spacer(Modifier.height(4.dp))
            HintText(st.partName)
        }

        Spacer(Modifier.height(10.dp))
        if (isLive) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (st.roomId != null) "LIVE  房间 ${st.roomId}" else "LIVE  ·  房间未定位",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (st.isPlaying) OkColor else DimColor,
                )
                Spacer(Modifier.weight(1f))
                Text("直播无进度", fontSize = 11.sp, color = Slate400)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${mmss(pos)} / ${if (st.durSec > 0) mmss(st.durSec) else "--:--"}",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (st.isPlaying) OkColor else DimColor,
                )
                Spacer(Modifier.weight(1f))
                Text("P${st.p}/${st.pageCount}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Slate400)
            }
            Spacer(Modifier.height(6.dp))
            FlowProgressBar(fraction)
        }

        Spacer(Modifier.height(8.dp))
        Text(
            (if (isLive) "直播间" else (st.bvid ?: "未解析 BV")) + "  ·  " + st.confidence +
                (if (st.seekable) "  ·  可 seek" else "") +
                (if (st.shared) "  ·  公用设备" else ""),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = Slate400,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (stale) "可能过期 ${age}s" else "${age}s 前",
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = if (stale) BadColor else Slate400,
        )

        if (needsRoom) {
            Spacer(Modifier.height(6.dp))
            HintText("这个直播间读不到标题/UP，填一次房间号会记住，下次直接接管。")
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FlowPrimaryButton(
                text = when {
                    busy -> "接管中…"
                    needsRoom -> "输入房间号"
                    else -> "接管"
                },
                onClick = if (needsRoom) onAskRoom else onTakeOver,
                enabled = if (needsRoom) !busy else (!busy && canOpen),
                modifier = Modifier.weight(1.2f),
            )
            FlowSecondaryButton(
                text = if (isLive) "打开直播间" else "浏览器续播",
                onClick = onWeb,
                enabled = canOpen,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCopy, enabled = canOpen) {
                Text("复制", fontSize = 11.sp, color = if (canOpen) Slate500 else Slate400)
            }
        }
    }
}