package com.relaychat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

internal enum class LauncherShortcut(val action: String) {
    NEW_CHAT("com.relaychat.action.NEW_CHAT"),
    IMAGES("com.relaychat.action.OPEN_IMAGES");

    companion object {
        fun fromAction(action: String?) = entries.firstOrNull { it.action == action }
    }

    fun openApp(context: Context) = Intent(context, MainActivity::class.java)
        .setAction(action)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

// Android clears the target task when launching a static shortcut. Only this
// transient activity lives in that task, so the existing chat stays intact.
class LauncherShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            LauncherShortcut.fromAction(intent.action)?.let { startActivity(it.openApp(this)) }
        }
        finish()
    }
}
