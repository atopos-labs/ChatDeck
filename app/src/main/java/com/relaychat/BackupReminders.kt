package com.relaychat

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import java.util.concurrent.TimeUnit

internal const val OPEN_BACKUP_ACTION = "com.relaychat.action.OPEN_BACKUP"

internal enum class BackupFrequency(val label: String, val interval: Long) {
    OFF("Off", 0),
    WEEKLY("Weekly", TimeUnit.DAYS.toMillis(7)),
    MONTHLY("Every 30 days", TimeUnit.DAYS.toMillis(30))
}

internal class BackupReminders(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("backup_reminders", Context.MODE_PRIVATE)
    private val alarms = app.getSystemService(AlarmManager::class.java)

    val frequency: BackupFrequency
        get() = BackupFrequency.entries.firstOrNull { it.name == prefs.getString("frequency", null) }
            ?: BackupFrequency.OFF
    val lastBackupAt: Long get() = prefs.getLong("lastBackupAt", 0L)

    fun save(next: BackupFrequency) = synchronized(lock) {
        if (frequency != next) {
            val due = if (next == BackupFrequency.OFF) 0L else System.currentTimeMillis() + next.interval
            prefs.edit { putString("frequency", next.name).putLong("due", due) }
        }
        scheduleLocked()
    }

    fun backupCompleted() = synchronized(lock) {
        val now = System.currentTimeMillis()
        val cadence = frequency
        prefs.edit {
            putLong("lastBackupAt", now)
            putLong("due", if (cadence == BackupFrequency.OFF) 0L else now + cadence.interval)
        }
        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        scheduleLocked()
    }

    fun schedule() = synchronized(lock) { scheduleLocked() }

    fun notifyIfDue() = synchronized(lock) {
        val cadence = frequency
        if (cadence == BackupFrequency.OFF) return@synchronized
        val now = System.currentTimeMillis()
        if (now >= prefs.getLong("due", 0)) {
            if (!postNotification()) {
                scheduleLocked(notBefore = now + RETRY_INTERVAL)
                return@synchronized
            }
            prefs.edit { putLong("due", now + cadence.interval) }
        }
        scheduleLocked()
    }

    private fun scheduleLocked(notBefore: Long = System.currentTimeMillis()) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val alarm = PendingIntent.getBroadcast(app, 0, Intent(app, BackupReminderReceiver::class.java).setAction(REMINDER_ACTION), flags)
        alarms.cancel(alarm)
        if (frequency == BackupFrequency.OFF) {
            app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, prefs.getLong("due", 0).coerceAtLeast(notBefore), alarm)
        }
    }

    private fun postNotification(): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Backup reminders", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val intent = Intent(app, MainActivity::class.java).setAction(OPEN_BACKUP_ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openBackup = PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle("Back up your ChatDeck chats")
            .setContentText("Tap to create a local ZIP backup.")
            .setContentIntent(openBackup)
            .setAutoCancel(true)
            .build()
        // Notification permission can change after the check.
        return runCatching { manager.notify(NOTIFICATION_ID, notification) }.isSuccess
    }

    companion object {
        private const val CHANNEL = "backup_reminders"
        private const val NOTIFICATION_ID = 102
        private val RETRY_INTERVAL = TimeUnit.HOURS.toMillis(1)
        internal const val REMINDER_ACTION = "com.relaychat.action.BACKUP_REMINDER"
        private val lock = Any()
    }
}

class BackupReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminders = BackupReminders(context)
        when (intent.action) {
            BackupReminders.REMINDER_ACTION -> reminders.notifyIfDue()
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> reminders.schedule()
        }
    }
}
