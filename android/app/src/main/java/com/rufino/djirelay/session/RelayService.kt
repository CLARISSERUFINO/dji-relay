package com.rufino.djirelay.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rufino.djirelay.R
import com.rufino.djirelay.camera.DroneCamera
import com.rufino.djirelay.net.LiveSender
import com.rufino.djirelay.sdk.SdkController.TAG
import com.rufino.djirelay.storage.PhoneRecorder
import com.rufino.djirelay.stream.StreamReceiver
import com.rufino.djirelay.telemetry.TelemetryCollector
import com.rufino.djirelay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service of type connectedDevice (spec 7.6) with a PARTIAL_WAKE_LOCK, started
 * and stopped by [RelaySession]. The work itself (stream, sender, recordings, camera)
 * lives in the app's objects; the service only keeps the process in the foreground and
 * shows the session state in its notification.
 */
class RelayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Relay session", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Live streaming and recordings in progress"
                    setShowBadge(false)
                }
            )
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DjiRelay:session")
            .apply { setReferenceCounted(false); acquire() }
        Log.i(TAG, "service: created, wake lock held")
        scope.launch {
            while (isActive) {
                delay(UPDATE_MS)
                if (foreground) nm.notify(NOTIFICATION_ID, build())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, build(), type)
            foreground = true
            Log.i(TAG, "service: in the foreground (connectedDevice)")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        Log.i(TAG, "service: stopped, wake lock released")
        super.onDestroy()
    }

    private fun build(): Notification {
        val live = LiveSender.state.value
        val stream = StreamReceiver.stats.value
        val camera = DroneCamera.state.value
        val phone = PhoneRecorder.state.value
        val battery = TelemetryCollector.battery.value
        val title = buildList {
            if (live.enabled) add(if (live.network == "wifi") "Live to ${live.pcIp}" else "Live: waiting for Wi-Fi")
            if (camera.recording) add("Drone REC %d:%02d".format(camera.recordingTimeS / 60, camera.recordingTimeS % 60))
            if (phone.recording) add("Phone REC")
        }.joinToString(" · ").ifEmpty { "DJI Relay" }
        val text = "Drone ${stream.framesPerSecond} fps · battery ${battery.text()}"
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val CHANNEL = "session"
        const val NOTIFICATION_ID = 1
        const val UPDATE_MS = 2_000L
    }
}
