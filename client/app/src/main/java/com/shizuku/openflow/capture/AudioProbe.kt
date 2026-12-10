package com.shizuku.openflow.capture

import android.content.Context

/**
 * 通用音频事实：系统当前有没有在放声音。
 *
 * 这是**整机**判断，不区分是哪个 App —— 只在「拿不到播放会话」时才拿它当"还在播"的旁证。
 * 拿不到音频状态时按"没在播"处理（fail-closed），不要凭空制造"播放中"。
 */
object AudioProbe {
    fun isMusicActive(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.isMusicActive
    } catch (t: Throwable) {
        false
    }
}