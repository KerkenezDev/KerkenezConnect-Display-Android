package dev.kerkenez.connect.display.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.kerkenez.connect.display.R
import dev.kerkenez.connect.display.crypto.DisplayIdentityStore
import dev.kerkenez.connect.display.display.DisplayPrefs

class DisplayReadinessService : Service() {
    private var server: DisplayReadinessServer? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.ready_service_title))
            .setContentText(getString(R.string.ready_service_text))
            .setSmallIcon(R.drawable.ic_stat_display)
            .setOngoing(true)
            .build()
        startForeground(1760, notif)
        server = DisplayReadinessServer(this, DisplayIdentityStore(this), DisplayPrefs(this)).also { it.start() }
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.ready_service_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "kdisp_readiness"
    }
}
