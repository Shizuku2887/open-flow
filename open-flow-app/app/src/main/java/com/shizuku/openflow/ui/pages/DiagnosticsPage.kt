package com.shizuku.openflow.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.capture.PlaybackBridge
import com.shizuku.openflow.ui.DimColor
import com.shizuku.openflow.ui.FlowSecondaryButton
import com.shizuku.openflow.ui.HintText
import com.shizuku.openflow.ui.MonoBlock
import com.shizuku.openflow.ui.SectionCard
import com.shizuku.openflow.ui.copyText
import com.shizuku.openflow.ui.theme.Slate100
import com.shizuku.openflow.ui.theme.Slate900

/** 第三页：自检与日志，出问题只看这里。 */
@Composable
fun DiagnosticsPage(
    selfCheck: String,
    diagnostics: String,
    logs: List<String>,
) {
    val ctx = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("诊断", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Text("B 站改版时，先说清楚断在哪一层。", fontSize = 12.sp, color = DimColor)

        SectionCard("自检") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Slate100, RoundedCornerShape(8.dp))
                    .padding(10.dp)
            ) {
                MonoBlock(selfCheck)
            }
            Spacer(Modifier.height(10.dp))
            FlowSecondaryButton(
                text = "抓取当前会话",
                onClick = {
                    CaptureEngine.log("当前会话：${PlaybackBridge.snapshot()}")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowSecondaryButton(
                text = "复制诊断（含全量 metadata）",
                onClick = {
                    copyText(
                        ctx,
                        "selfCheck:\n$selfCheck\n\nmetadata:\n${diagnostics.ifBlank { "(无)" }}",
                        tip = "已复制，可直接贴给开发者",
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            HintText("keys 那行最值钱：B 站哪天把 MEDIA_ID 拿掉，这里立刻能看到，也只需要改 BiliAdapter。")
        }

        SectionCard("metadata 快照") {
            if (diagnostics.isBlank()) {
                HintText("还没有采样。")
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Slate100, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    MonoBlock(diagnostics.lines().take(14).joinToString("\n"))
                }
                if (diagnostics.lines().size > 14) {
                    Spacer(Modifier.height(4.dp))
                    HintText("…（完整内容点上面的复制）")
                }
            }
        }

        SectionCard("日志") {
            if (logs.isEmpty()) {
                HintText("暂无日志")
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Slate100, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    MonoBlock(logs.takeLast(18).joinToString("\n"))
                }
            }
        }

        Spacer(Modifier.height(4.dp))
    }
}