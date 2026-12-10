package com.shizuku.openflow

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.shizuku.openflow.model.FlowState
import com.shizuku.openflow.net.StateClient
import com.shizuku.openflow.restore.RestoreEngine
import com.shizuku.openflow.service.FlowService
import com.shizuku.openflow.ui.HomeScreen
import com.shizuku.openflow.ui.OnboardingScreen
import com.shizuku.openflow.ui.theme.OpenFlowTheme
import com.shizuku.openflow.widget.FlowWidget

class MainActivity : ComponentActivity() {

    companion object {
        /** 桌面小组件点了某一行时带过来的设备 ID */
        const val EXTRA_TAKEOVER_DEVICE = "takeover_device_id"
    }

    private val ui = Handler(Looper.getMainLooper())

    private val notiPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也能跑，只是没有常驻通知 */ }

    private fun askPostNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notiPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (t: Throwable) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    /**
     * 小组件点某一行 → 这里接管。
     *
     * 故意**不**走 Compose 的 LaunchedEffect：接管要等 B 站起 session（最长 20 秒），
     * 期间界面可能被切走/重建，挂在组合作用域上会被「LeftCompositionCancellation」打断
     * （实测就是这个死法）。所以先在后台线程把目标解析出来，再交给 RestoreEngine 的应用级作用域。
     */
    private fun handleTakeoverIntent(intent: Intent?) {
        val deviceId = intent?.getStringExtra(EXTRA_TAKEOVER_DEVICE)?.takeIf { it.isNotBlank() }
            ?: return
        intent.removeExtra(EXTRA_TAKEOVER_DEVICE)
        val ctx: Context = applicationContext
        Thread {
            val state = resolveDevice(ctx, deviceId)
            ui.post {
                if (state == null) {
                    Toast.makeText(ctx, "设备已不在线，无法接管", Toast.LENGTH_SHORT).show()
                } else {
                    RestoreEngine.takeOverAsync(ctx, state)
                }
            }
        }.start()
    }

    /** 先问后端要最新列表（顺手刷新小组件缓存），拿不到再退回小组件缓存。 */
    private fun resolveDevice(ctx: Context, deviceId: String): FlowState? {
        val base = AppPrefs.backendUrl(ctx)
        val token = AppPrefs.deviceToken(ctx)
        if (base.isNotBlank() && token.isNotBlank()) {
            val list = StateClient.listDevices(base, token)
            if (list.isNotEmpty()) {
                FlowWidget.push(ctx, list)
                list.firstOrNull { it.deviceId == deviceId }?.let { return it }
            }
        }
        return FlowWidget.cached(ctx).firstOrNull { it.deviceId == deviceId }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleTakeoverIntent(intent)
        // 浅色玻璃风：状态栏/导航栏都用深色图标
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(transparent, transparent),
            navigationBarStyle = SystemBarStyle.light(transparent, transparent),
        )

        setContent {
            OpenFlowTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // 首次启动先走引导页；配完（或跳过）才进主界面
                    var onboarded by remember { mutableStateOf(AppPrefs.onboarded(this)) }

                    if (!onboarded) {
                        OnboardingScreen(
                            onRequestNotiPermission = { askPostNotification() },
                            onOpenNotiSettings = { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) },
                            onOpenBatterySettings = { openSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                            onOpenUsageSettings = { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) },
                            onFinish = { onboarded = true },
                        )
                    } else {
                        HomeScreen(
                            onRequestNotiPermission = { askPostNotification() },
                            onOpenNotiSettings = { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) },
                            onOpenBatterySettings = { openSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                            onOpenUsageSettings = { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) },
                            onRestartOnboarding = {
                                AppPrefs.setOnboarded(this, false)
                                onboarded = false
                            },
                        )
                    }
                }
            }
        }

        if (AppPrefs.onboarded(this)) {
            askPostNotification()
            if (AppPrefs.autoStart(this)) {
                FlowService.start(this)
            }
        }
    }

    /** 小组件点击时应用常驻在后台，走这里收接管目标 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTakeoverIntent(intent)
    }
}