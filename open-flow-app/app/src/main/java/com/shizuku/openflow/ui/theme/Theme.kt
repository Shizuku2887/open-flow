package com.shizuku.openflow.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 只做浅色玻璃风，和 open-flow-ui 保持一致（不跟随系统深色 / 动态取色）。
 */
private val FlowColorScheme = lightColorScheme(
    primary = FlowBlue,
    onPrimary = Color.White,
    primaryContainer = FlowBlueSoft,
    onPrimaryContainer = FlowBlue,
    secondary = Sky600,
    onSecondary = Color.White,
    secondaryContainer = Sky50,
    onSecondaryContainer = Sky600,
    background = FlowBgMid,
    onBackground = Slate900,
    surface = Color.White,
    onSurface = Slate900,
    surfaceVariant = Slate100,
    onSurfaceVariant = Slate500,
    outline = Slate200,
    outlineVariant = Slate200,
    error = Rose600,
    onError = Color.White,
)

@Composable
fun OpenFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FlowColorScheme,
        typography = Typography,
        content = content,
    )
}