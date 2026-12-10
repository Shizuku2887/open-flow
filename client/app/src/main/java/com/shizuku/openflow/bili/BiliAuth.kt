package com.shizuku.openflow.bili

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * B 站登录态（cookie）保管。
 * 只用它调 history 接口（同步"最近在看哪个直播间"），不碰别的。
 * 安全：Keystore 里的 AES-GCM 密钥加密后存 SharedPreferences，明文不落盘。
 */
object BiliAuth {
    private const val PREF = "open_flow"
    private const val KEY_COOKIE = "biliCookieEnc"
    private const val KEY_ALIAS = "openflow_bili_cookie"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    fun save(ctx: Context, cookie: String) {
        val plain = cookie.trim()
        if (plain.isEmpty()) return
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(plain.toByteArray())
            val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs(ctx).edit().putString(KEY_COOKIE, blob).apply()
        } catch (t: Throwable) {
            android.util.Log.w("OpenFlow", "保存 B 站 cookie 失败：${t.message}")
        }
    }

    fun cookie(ctx: Context): String? {
        val blob = prefs(ctx).getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val parts = blob.split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data))
        } catch (t: Throwable) {
            null
        }
    }

    fun clear(ctx: Context) = prefs(ctx).edit().remove(KEY_COOKIE).apply()

    fun loggedIn(ctx: Context): Boolean = !cookie(ctx).isNullOrBlank()

    /** 从 cookie 里取 DedeUserID（B 站 uid），只用于展示 */
    fun uid(ctx: Context): String? {
        val c = cookie(ctx) ?: return null
        return Regex("DedeUserID=(\\d+)").find(c)?.groupValues?.getOrNull(1)
    }

    fun hasSessData(cookie: String?): Boolean =
        cookie?.contains("SESSDATA=", ignoreCase = true) == true
}