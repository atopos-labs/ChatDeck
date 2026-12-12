package com.relaychat

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the process eligible to continue an already-running reply; it does not run or resume a request. */
object ReplyNotificationProgress {
    private val lock = Any()
    private var active = false
    private var receiving = false

    /** Call from the visible UI when starting a reply. False means Android refused the service. */
    fun start(context: Context): Boolean = synchronized(lock) {
        val app = context.applicationContext
        active = true
        receiving = false
        try {
            app.startForegroundService(Intent(app, ReplyProgressService::class.java))
            true
        } catch (_: IllegalStateException) {
            active = false
            false
        } catch (_: SecurityException) {
            active = false
            false
        }
    }

    /** Refresh the generic indeterminate progress notification while a reply is running. */
    fun update(context: Context) = synchronized(lock) {
        if (active) {
            receiving = true
            val app = context.applicationContext
            if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return@synchronized
            }
            val manager = app.getSystemService(NotificationManager::class.java)
            ensureChannel(manager)
            try {
                manager.notify(NOTIFICATION_ID, notification(app))
            } catch (_: SecurityException) {
                // Notification permission can be revoked while a request is running.
            }
        }
    }

    /** Call in the request's finally block, including cancellation and failures. */
    fun stop(context: Context) = synchronized(lock) {
        active = false
        receiving = false
        val app = context.applicationContext
        val service = Intent(app, ReplyProgressService::class.java)
        app.stopService(service)
        // An update may have posted before the service had a foreground notification to remove.
        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    internal fun isActive(): Boolean = synchronized(lock) { active }

    internal const val NOTIFICATION_ID = 4101
    private const val CHANNEL_ID = "reply_progress"

    internal fun ensureChannel(manager: NotificationManager) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Reply progress", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress while ChatDeck generates a reply"
            setShowBadge(false)
        })
    }

    internal fun notification(context: Context): Notification {
        val openApp = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("ChatDeck is generating a reply")
            .setContentText(synchronized(lock) { if (receiving) "Receiving reply" else "Waiting for the model" })
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
    }
}

class ReplyProgressService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        ReplyNotificationProgress.ensureChannel(manager)
        // Android requires promotion immediately, before any asynchronous work.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ReplyNotificationProgress.NOTIFICATION_ID, ReplyNotificationProgress.notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(ReplyNotificationProgress.NOTIFICATION_ID, ReplyNotificationProgress.notification(this))
            }
        } catch (_: SecurityException) {
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // An already-queued start can arrive after cancellation.
        if (!ReplyNotificationProgress.isActive()) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf(startId)
    }
}
