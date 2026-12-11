package com.relaychat

import android.graphics.Color
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import com.relaychat.ui.RelayApp
import com.relaychat.ui.RelayTheme
import com.relaychat.ui.StorageStartupScreen
import com.relaychat.ui.rememberChatAppearance

class MainActivity : ComponentActivity() {
    private val chatViewModel: ChatViewModel by lazy { ViewModelProvider(this)[ChatViewModel::class.java] }

    private var pendingShortcut by mutableStateOf<LauncherShortcut?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            receiveLaunch(intent)
        } else {
            pendingShortcut = LauncherShortcut.fromAction(savedInstanceState.getString("pendingShortcut"))
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.decorView.isForceDarkAllowed = false
        }
        val systemBars = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            val previousTheme by chatViewModel.legacyTheme.collectAsStateWithLifecycle()
            val chatAppearance = rememberChatAppearance()
            val appearance = chatAppearance.value.theme ?: previousTheme
            val dark = when (appearance) {
                AppearanceMode.LIGHT -> false
                AppearanceMode.DARK -> true
                AppearanceMode.SYSTEM -> isSystemInDarkTheme()
            }
            val privateChatOpen = chatViewModel.privateChat != null
            SideEffect {
                systemBars.isAppearanceLightStatusBars = !dark
                systemBars.isAppearanceLightNavigationBars = !dark
                if (privateChatOpen) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            RelayTheme(dark, wallpaperColors = chatAppearance.value.wallpaperColors, trueBlack = chatAppearance.value.trueBlack) {
                if (chatViewModel.ready) {
                    RelayApp(chatViewModel, appearance, chatAppearance, pendingShortcut) { pendingShortcut = null }
                } else {
                    StorageStartupScreen(chatViewModel.storageOpenFailed, chatViewModel::openStorage)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingShortcut", pendingShortcut?.action)
    }

    override fun onResume() {
        super.onResume()
        runCatching { BackupReminders(this).notifyIfDue() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveLaunch(intent)
    }

    private fun receiveLaunch(intent: Intent?) {
        pendingShortcut = LauncherShortcut.fromAction(intent?.action)
        if (pendingShortcut != null) return
        if (intent?.action == OPEN_BACKUP_ACTION) {
            chatViewModel.requestBackupPage()
            return
        }
        if (intent?.action == OPEN_SCHEDULES_ACTION) {
            chatViewModel.requestSchedules()
            return
        }
        if (intent?.action == OPEN_USAGE_SPEND_ACTION) {
            chatViewModel.requestUsageSpend()
            return
        }
        if (intent?.action == Intent.ACTION_PROCESS_TEXT) {
            runCatching { parseSelectedText(intent) }.getOrNull()?.let(chatViewModel::acceptSelectedText)
            return
        }
        runCatching { parseSharedInput(intent) }.getOrNull()?.let(chatViewModel::acceptSharedInput)
    }
}
