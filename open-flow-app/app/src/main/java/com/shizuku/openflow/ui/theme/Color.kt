package com.shizuku.openflow.ui.theme

import androidx.compose.ui.graphics.Color

// 与 open-flow-ui 对齐的调色板（蓝 + 石板灰 + 半透明白玻璃）
val FlowBlue = Color(0xFF2563EB)
val FlowBlueSoft = Color(0xFFEFF6FF)
val FlowSky = Color(0xFF0EA5E9)
val Sky600 = Color(0xFF0284C7)
val Sky50 = Color(0xFFF0F9FF)

val FlowBgTop = Color(0xFFEAF1FA)
val FlowBgMid = Color(0xFFF7F9FC)
val FlowBgBottom = Color(0xFFF5F7FB)

val Slate900 = Color(0xFF0F172A)
val Slate700 = Color(0xFF334155)
val Slate600 = Color(0xFF475569)
val Slate500 = Color(0xFF64748B)
val Slate400 = Color(0xFF94A3B8)
val Slate200 = Color(0xFFE2E8F0)
val Slate100 = Color(0xFFF1F5F9)

val Emerald600 = Color(0xFF059669)
val Emerald50 = Color(0xFFECFDF5)
val Rose600 = Color(0xFFE11D48)
val Rose50 = Color(0xFFFFF1F2)
val Amber600 = Color(0xFFD97706)
val Amber50 = Color(0xFFFFFBEB)

/** 卡片玻璃感：白色 62% + 白色描边 */
val GlassFill = Color(0x9EFFFFFF)
val GlassBorder = Color(0xBFFFFFFF)
val GlassWhiter = Color(0xB8FFFFFF)

/**
 * 卡片本体填充：96% 白。之前用 62% 会让「平台投影」透上来，
 * 在卡片内侧形成一圈灰边（阴影只能留在外侧，所以底色必须够实）。
 */
val CardFill = Color(0xF5FFFFFF)

/** 卡片发丝边：10% 蓝灰，用来在浅色渐变上勾出边界（纯白描边看不见） */
val CardEdge = Color(0x1A1E3A8A)