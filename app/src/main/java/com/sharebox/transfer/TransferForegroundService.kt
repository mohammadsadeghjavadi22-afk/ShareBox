package com.sharebox.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/** Keeps the process eligible to continue an active local transfer while the UI is backgrounded. */
class TransferForegroundService : Service() {
    private var transferWakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "انتقال فایل ShareBox", NotificationManager.IMPORTANCE_LOW).apply {
                description = "وضعیت انتقال فایل در حال اجرا"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { releaseWakeLock(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "انتقال فایل فعال است"
                val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_upload)
                    .setContentTitle("ShareBox")
                    .setContentText(title)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build()
                startForeground(NOTIFICATION_ID, notification)
                if (transferWakeLock?.isHeld != true) {
                    val power = getSystemService(POWER_SERVICE) as PowerManager
                    transferWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShareBox:Transfer").apply {
                        setReferenceCounted(false)
                        acquire(4 * 60 * 60 * 1000L)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        try { if (transferWakeLock?.isHeld == true) transferWakeLock?.release() } catch (_: Exception) {}
        transferWakeLock = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.sharebox.transfer.START"
        const val ACTION_STOP = "com.sharebox.transfer.STOP"
        const val EXTRA_TITLE = "title"
        private const val CHANNEL_ID = "sharebox_transfer"
        private const val NOTIFICATION_ID = 45454
    }
}
