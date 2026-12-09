package com.relaychat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

internal const val OPEN_USAGE_SPEND_ACTION = "com.relaychat.action.OPEN_USAGE_SPEND"

internal object UsageBudgetNotifications {
    private const val CHANNEL = "usage_budget"
    private const val NOTIFICATION_ID = 103

    fun enabled(context: Context): Boolean =
        appNotificationsEnabled(context) && context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun settingsIntent(context: Context): Intent {
        val showChannel = appNotificationsEnabled(context) &&
            context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL) != null
        return Intent(if (showChannel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .apply { if (showChannel) putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL) }
    }

    private fun appNotificationsEnabled(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    @SuppressLint("MissingPermission") // Permission can change after enabled(); record delivery only if notify succeeds.
    fun post(context: Context): Boolean {
        if (!enabled(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Usage budget", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = Intent(context, MainActivity::class.java).setAction(OPEN_USAGE_SPEND_ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openSpend = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("ChatDeck budget reached")
            .setContentText("Open ChatDeck to review today’s estimated spend.")
            .setContentIntent(openSpend)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        return runCatching { manager.notify(NOTIFICATION_ID, notification) }.isSuccess
    }
}
