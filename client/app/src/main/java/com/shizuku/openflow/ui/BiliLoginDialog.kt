package com.shizuku.openflow.ui

import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.shizuku.openflow.capture.CaptureEngine
import com.shizuku.openflow.bili.BiliAuth

/**
 * B 站登录（用于读"观看历史"同步直播间）。
 * 用 WebView 打开 passport.bilibili.com，扫码或账号登录都行；
 * 登录完成后从 CookieManager 取 cookie（SESSDATA 等），加密存本机。
 */
@Composable
fun BiliLoginDialog(onClose: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onClose(false) },
        title = { Text("登录 B 站账号") },
        text = {
            Box(Modifier.fillMaxWidth().height(520.dp)) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().removeAllCookies(null)
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    val cookie = CookieManager.getInstance()
                                        .getCookie("https://www.bilibili.com")
                                    if (BiliAuth.hasSessData(cookie)) {
                                        BiliAuth.save(ctx, cookie!!)
                                        CaptureEngine.log(
                                            "B 站登录成功：" +
                                                (BiliAuth.uid(ctx)?.let { "UID $it" } ?: "cookie 已保存")
                                        )
                                        onClose(true)
                                    }
                                }
                            }
                            loadUrl("https://passport.bilibili.com/login")
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(false) }) { Text("关闭") }
        },
    )
}