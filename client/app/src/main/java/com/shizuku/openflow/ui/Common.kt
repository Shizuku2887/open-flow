package com.shizuku.openflow.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shizuku.openflow.service.FlowNotificationListener
import com.shizuku.openflow.ui.theme.Amber50
import com.shizuku.openflow.ui.theme.Amber600
import com.shizuku.openflow.ui.theme.CardEdge
import com.shizuku.openflow.ui.theme.CardFill
import com.shizuku.openflow.ui.theme.Emerald50
import com.shizuku.openflow.ui.theme.Emerald600
import com.shizuku.openflow.ui.theme.FlowBgBottom
import com.shizuku.openflow.ui.theme.FlowBgMid
import com.shizuku.openflow.ui.theme.FlowBgTop
import com.shizuku.openflow.ui.theme.FlowBlue
import com.shizuku.openflow.ui.theme.Rose50
import com.shizuku.openflow.ui.theme.Rose600
import com.shizuku.openflow.ui.theme.Sky50
import com.shizuku.openflow.ui.theme.Sky600
import com.shizuku.openflow.ui.theme.Slate100
import com.shizuku.openflow.ui.theme.Slate200
import com.shizuku.openflow.ui.theme.Slate400
import com.shizuku.openflow.ui.theme.Slate500
import com.shizuku.openflow.ui.theme.Slate600
import com.shizuku.openflow.ui.theme.Slate900

internal val OkColor = Emerald600
internal val BadColor = Rose600
internal val DimColor = Slate500
internal val WarnColor = Amber600

enum class ChipTone { Success, Info, Warn, Danger, Neutral }

@Composable
internal fun FlowBackground(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.horizontalGradient(listOf(FlowBgTop, FlowBgMid, FlowBgBottom))
            )
    ) { content() }
}

/**
 * 卡片阴影自己画，不用 `Modifier.shadow`：
 * 一是平台阴影对 96% 白色卡片几乎不可见，二是 `Modifier.shadow` 会在半透明底下的
 * padding 区透出来，形成一圈发灰的内框（之前看到的那圈「脏边框」就是这个）。
 * 这里用 BlurMaskFilter 画一层柔和圆角阴影，卡片本体压在上面，阴影只留在外侧。
 */
private fun Modifier.softShadow(
    cornerRadius: Dp,
    blur: Dp = 12.dp,
    dropY: Dp = 4.dp,
    color: Int = android.graphics.Color.argb(36, 15, 23, 42),
): Modifier = this.drawBehind {
    val r = cornerRadius.toPx()
    val b = blur.toPx()
    val dy = dropY.toPx()
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true
        this.color = color
        maskFilter = android.graphics.BlurMaskFilter(b, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawRoundRect(0f, dy, size.width, size.height + dy, r, r, paint)
    }
}

@Composable
internal fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .softShadow(cornerRadius = 14.dp)
            .background(CardFill, shape)
            // 10% 蓝灰发丝边：卡片本身是白的，纯白描边看不见，靠这层勾出边界
            .border(BorderStroke(1.dp, CardEdge), shape)
            .padding(14.dp)
    ) {
        Column(content = content)
    }
}

@Composable
internal fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    GlassCard {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Slate900)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
internal fun StatusChip(text: String, tone: ChipTone) {
    val bg: Color = when (tone) {
        ChipTone.Success -> Emerald50
        ChipTone.Info -> Sky50
        ChipTone.Warn -> Amber50
        ChipTone.Danger -> Rose50
        ChipTone.Neutral -> Slate100
    }
    val fg: Color = when (tone) {
        ChipTone.Success -> Emerald600
        ChipTone.Info -> Sky600
        ChipTone.Warn -> Amber600
        ChipTone.Danger -> Rose600
        ChipTone.Neutral -> Slate500
    }
    Text(
        text = text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
internal fun FlowPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = FlowBlue,
            contentColor = Color.White,
            disabledContainerColor = FlowBlue.copy(alpha = 0.35f),
            disabledContentColor = Color.White.copy(alpha = 0.8f),
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
    ) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun FlowSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, CardEdge),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            // 卡片本身现在是白的，次级按钮用浅灰底 + 发丝边才看得出是个按钮
            containerColor = Slate100,
            contentColor = Slate600,
            disabledContainerColor = Slate100.copy(alpha = 0.5f),
            disabledContentColor = Slate400,
        ),
    ) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** 和网页进度条一致的 6dp 圆角轨道 + 蓝青渐变 */
@Composable
internal fun FlowProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .background(Slate200, RoundedCornerShape(50))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .background(
                    Brush.horizontalGradient(listOf(Color(0xFF38BDF8), FlowBlue)),
                    RoundedCornerShape(50),
                )
        )
    }
}

@Composable
internal fun KeyValueRow(label: String, value: String, mono: Boolean = false, valueColor: Color = Slate600) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, color = Slate400, modifier = Modifier.width(76.dp))
        Text(
            value,
            fontSize = 12.sp,
            color = valueColor,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun StatusRow(label: String, value: String, good: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, color = Slate500, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 12.sp,
            color = if (good) Emerald600 else Rose600,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun HintText(text: String) {
    Text(text, fontSize = 11.sp, color = Slate400)
}

@Composable
internal fun MonoBlock(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        fontFamily = FontFamily.Monospace,
        color = Slate500,
        modifier = modifier,
    )
}

internal fun mmss(sec: Long): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
}

internal fun copyText(ctx: Context, text: String, tip: String = "已复制") {
    try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("openflow", text))
        Toast.makeText(ctx, tip, Toast.LENGTH_SHORT).show()
    } catch (t: Throwable) {
        Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show()
    }
}

internal fun isNotificationAccessEnabled(ctx: Context): Boolean {
    val flat = try {
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
    } catch (t: Throwable) {
        null
    } ?: return false
    val cn = ComponentName(ctx, FlowNotificationListener::class.java)
    return flat.contains(cn.flattenToString()) ||
        flat.contains("${ctx.packageName}/${FlowNotificationListener::class.java.name}") ||
        flat.contains(ctx.packageName)
}

internal fun isIgnoringBattery(ctx: Context): Boolean = try {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    pm.isIgnoringBatteryOptimizations(ctx.packageName)
} catch (t: Throwable) {
    false
}