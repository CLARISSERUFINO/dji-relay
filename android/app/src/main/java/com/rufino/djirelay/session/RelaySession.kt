package com.rufino.djirelay.session

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.rufino.djirelay.camera.DroneCamera
import com.rufino.djirelay.net.LiveSender
import com.rufino.djirelay.net.MessageBus
import com.rufino.djirelay.sdk.SdkController
import com.rufino.djirelay.sdk.SdkController.TAG
import com.rufino.djirelay.storage.PhoneRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The session (spec 7.6): while live streaming, the phone recording or the drone
 * recording is on, [RelayService] runs in the foreground with a partial wake lock, so
 * that Android keeps the app running with the screen off or in the background.
 *
 * Also reports the aircraft and remote controller connections as events
 * (`aircraft_connection`, `rc_connection`), so that interruptions are marked in the data.
 */
object RelaySession {

    private var started = false

    fun start(context: Context, scope: CoroutineScope) {
        if (started) return
        started = true
        val app = context.applicationContext

        scope.launch {
            combine(
                LiveSender.state.map { it.enabled },
                PhoneRecorder.state.map { it.recording },
                DroneCamera.state.map { it.recording },
            ) { live, phone, drone -> live || phone || drone }
                .distinctUntilChanged()
                .collect { active ->
                    val intent = Intent(app, RelayService::class.java)
                    if (active) {
                        Log.i(TAG, "session: active, starting the foreground service")
                        ContextCompat.startForegroundService(app, intent)
                    } else {
                        Log.i(TAG, "session: idle, stopping the foreground service")
                        app.stopService(intent)
                    }
                }
        }

        scope.launch {
            SdkController.state.map { it.aircraftConnected }.distinctUntilChanged().drop(1).collect { c ->
                Log.i(TAG, "session: aircraft ${if (c) "connected" else "disconnected"}")
                MessageBus.event("aircraft_connection") { it.put("connected", c) }
            }
        }
        scope.launch {
            SdkController.state.map { it.rcConnected }.distinctUntilChanged().drop(1).collect { c ->
                Log.i(TAG, "session: remote controller ${if (c) "connected" else "disconnected"}")
                MessageBus.event("rc_connection") { it.put("connected", c) }
            }
        }
    }
}
