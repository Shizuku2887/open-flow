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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.bili.SearchCandidate
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.restore.RestoreEngine
import com.shizuku.openflow.ui.ChipTone
import com.shizuku.openflow.ui.DimColor
import com.shizuku.openflow.ui.FlowPrimaryButton
import com.shizuku.openflow.ui.FlowProgressBar
import com.shizuku.openflow.ui.FlowSecondaryButton
import com.shizuku.openflow.ui.GlassCard
import com.shizuku.openflow.ui.HintText
import com.shizuku.openflow.ui.KeyValueRow
import com.shizuku.openflow.ui.OkColor
import com.shizuku.openflow.ui.SectionCard
import com.shizuku.openflow.ui.StatusChip
import com.shizuku.openflow.ui.copyText
import com.shizuku.openflow.ui.mmss
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate700
import com.shizuku.openflow.ui.theme.Slate900

/** 第二页：本机正在放什么，以及内容定位得准不准。 */
@Composable
fun SessionPage(
    state: FlowState?,
    candidates: List<SearchCandidate>,
    onUseCandidate: (SearchCandidate) -> Unit,
) {
    val ctx = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("本机播放", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Text("这里只关心「自己」，不会动别的设备。", fontSize = 12.sp, color = DimColor)

        GlassCard {
            if (state == null || (!state.active && state.playState == 0 && state.title == null)) {
                Text("没有检测到 B 站播放", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Slate900)
                Spacer(Modifier.height(4.dp))
                HintText("打开 B 站放一个视频，这里会立刻出现标题、BV、进度。")
                return@GlassCard
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        state.title ?: "(无标题)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Slate900,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!state.partName.isNullOrBlank() && state.partName != state.title) {
                        HintText(state.partName)
                    }
                }
                Spacer(Modifier.width(8.dp))
                StatusChip(
                    text = when {
                        state.isPlaying -> "播放中 ×${state.speed}"
                        state.playState == 2 -> "已暂停"
                        else -> "未在播放"
                    },
                    tone = if (state.isPlaying) ChipTone.Success else ChipTone.Neutral,
                )
            }

            val pos = state.positionSecAt().toLong()
            val isLive = state.live
            Spacer(Modifier.height(10.dp))
            if (isLive) {
                Text(
                    if (state.roomId != null) "LIVE  房间 ${state.roomId}" else "LIVE  ·  房间未定位",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (state.isPlaying) OkColor else DimColor,
                )
                Text("直播无进度", fontSize = 11.sp, color = Slate400)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${mmss(pos)} / ${if (state.durSec > 0) mmss(state.durSec) else "--:--"}",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (state.isPlaying) OkColor else DimColor,
                    )
                    Spacer(Modifier.weight(1f))
                    Text("P${state.p}/${state.pageCount}", fontSize = 11.sp, color = Slate400)
                }
                Spacer(Modifier.height(6.dp))
                FlowProgressBar(
                    fraction = if (state.durSec > 0) pos.toFloat() / state.durSec.toFloat() else 0f
                )
            }

            Spacer(Modifier.height(10.dp))
            KeyValueRow("BV", if (state.live) "—（直播）" else (state.bvid ?: "未解析"), mono = true)
            KeyValueRow("room", state.roomId?.toString() ?: "-", mono = true)
            KeyValueRow("cid", state.cid ?: "-", mono = true)
            KeyValueRow("mediaId", state.mediaId ?: "-", mono = true)
            KeyValueRow("定位方式", state.confidence, mono = true)
            KeyValueRow("可 seek", if (state.seekable) "是" else "否", valueColor = Slate700)
            KeyValueRow("seq", state.seq.toString(), mono = true)

            if (!state.bvid.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                FlowSecondaryButton(
                    text = "复制续播链接",
                    onClick = {
                        copyText(
                            ctx,
                            RestoreEngine.webUrl(state.bvid, state.p, state.positionSecAt().toLong())
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SectionCard("候选 BV（搜索兜底，点一下记住）") {
            if (candidates.isEmpty() || state?.title == null) {
                HintText("没有候选。只有在 mediaId 不可用、且标题搜索没命中时，这里才会列出来。")
                return@SectionCard
            }
            candidates.forEach { c ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${c.bvid}  ·  ${mmss(c.durationSec)}",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Slate900,
                        )
                        Text(
                            (if (c.diffSec < 0) "时长未知" else "偏差 ${c.diffSec}s") + "  ·  " + c.title,
                            fontSize = 10.sp,
                            color = Slate400,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    FlowPrimaryButton(text = "用这个", onClick = { onUseCandidate(c) })
                }
            }
            Spacer(Modifier.height(4.dp))
            HintText("时长是硬指纹：偏差 0–3s 基本就是同一条稿。")
        }

        Spacer(Modifier.height(4.dp))
    }
}