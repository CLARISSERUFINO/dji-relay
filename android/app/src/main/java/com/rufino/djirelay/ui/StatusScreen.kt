package com.rufino.djirelay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rufino.djirelay.camera.CameraPreset
import com.rufino.djirelay.camera.CameraState
import com.rufino.djirelay.camera.DroneCamera
import com.rufino.djirelay.camera.PresetName
import com.rufino.djirelay.net.LiveSettings
import com.rufino.djirelay.net.LiveState
import com.rufino.djirelay.sdk.SdkState
import com.rufino.djirelay.storage.RecorderState
import com.rufino.djirelay.stream.StreamStats
import com.rufino.djirelay.telemetry.BatteryState
import dji.sdk.keyvalue.value.camera.CameraFocusMode
import dji.sdk.keyvalue.value.camera.CameraISO
import dji.sdk.keyvalue.value.camera.CameraShutterSpeed
import dji.sdk.keyvalue.value.common.ComponentIndexType

private val Ok = Color(0xFF81C784)
private val Bad = Color(0xFFE57373)
private val Neutral = Color(0xFFB0BEC5)
private val Warn = Color(0xFFFFD54F)

/** White normally, yellow on the low-battery warning, red on the serious one. */
private fun batteryColor(b: BatteryState): Color = when {
    b.seriousLow -> Bad
    b.low -> Warn
    else -> Color.White
}

/** Status panel on the left, pilot view on the right. */
@Composable
fun StatusScreen(
    state: SdkState,
    stream: StreamStats,
    recorder: RecorderState,
    live: LiveState,
    battery: BatteryState,
    camera: CameraState,
    onPcIpChange: (String) -> Unit,
    onLiveStreamingChange: (Boolean) -> Unit,
    locationGranted: Boolean,
    pilotViewOn: Boolean,
    onPilotViewChange: (Boolean) -> Unit,
    onPhoneRecordingChange: (Boolean) -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        Row(Modifier.fillMaxSize()) {
            StatusPanel(
                state = state,
                stream = stream,
                recorder = recorder,
                live = live,
                battery = battery,
                camera = camera,
                onPcIpChange = onPcIpChange,
                onLiveStreamingChange = onLiveStreamingChange,
                locationGranted = locationGranted,
                pilotViewOn = pilotViewOn,
                onPilotViewChange = onPilotViewChange,
                onPhoneRecordingChange = onPhoneRecordingChange,
                modifier = Modifier
                    .width(300.dp)
                    .fillMaxHeight()
                    .background(Color(0xFF15191C))
                    .padding(12.dp),
            )
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                val canShow = state.aircraftConnected && state.cameraIndex != ComponentIndexType.UNKNOWN
                when {
                    !pilotViewOn -> Placeholder("Pilot view off")
                    !canShow -> Placeholder("Waiting for the drone camera")
                    else -> {
                        PilotView(cameraIndex = state.cameraIndex, modifier = Modifier.fillMaxSize())
                        // Battery over the video: DJI Fly is closed while the app runs.
                        Text(
                            "Battery  ${battery.text()}",
                            color = batteryColor(battery),
                            fontSize = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .background(Color(0x99000000))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPanel(
    state: SdkState,
    stream: StreamStats,
    recorder: RecorderState,
    live: LiveState,
    battery: BatteryState,
    camera: CameraState,
    onPcIpChange: (String) -> Unit,
    onLiveStreamingChange: (Boolean) -> Unit,
    locationGranted: Boolean,
    pilotViewOn: Boolean,
    onPilotViewChange: (Boolean) -> Unit,
    onPhoneRecordingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("DJI Relay", style = MaterialTheme.typography.titleMedium, color = Color.White)
        Spacer(Modifier.height(4.dp))

        Section("SDK")
        Item("Init", state.initEvent ?: "not started", if (state.initEvent == "INITIALIZE_COMPLETE") Ok else Neutral)
        Item(
            "Registration",
            when {
                state.registered -> "SDK registered"
                state.registerError != null -> "failed: ${state.registerError}"
                else -> "pending"
            },
            when {
                state.registered -> Ok
                state.registerError != null -> Bad
                else -> Neutral
            },
        )
        Item("MSDK", state.sdkVersion ?: "-")
        Item("Location permission", if (locationGranted) "granted" else "not granted", if (locationGranted) Ok else Bad)

        Section("Drone")
        Item(
            "Connection",
            if (state.aircraftConnected) "connected" else "disconnected",
            if (state.aircraftConnected) Ok else Bad,
        )
        Item("Product", state.productType ?: "-")
        Item("Product id", state.productId?.toString() ?: "-")
        Item("Firmware", state.aircraftFirmware ?: "-")
        Item("Battery", battery.text(), batteryColor(battery))

        Section("Remote controller")
        Item("Connection", if (state.rcConnected) "connected" else "disconnected", if (state.rcConnected) Ok else Bad)
        Item("Firmware", state.rcFirmware ?: "-")
        Item("Firmware target", state.rcFirmwareTarget ?: "-")

        Section("Camera stream")
        Item("Available", if (state.availableCameras.isEmpty()) "-" else state.availableCameras.joinToString())
        Item("Using", state.cameraIndex.name)
        Item("Listener", if (stream.attached) "receiving" else "not attached", if (stream.attached) Ok else Neutral)
        Item("Codec", stream.mime ?: "-")
        Item("Format", if (stream.width > 0) "${stream.width}×${stream.height} @ ${stream.frameRate}" else "-")
        Item("Frames/s", stream.framesPerSecond.toString())
        Item("Rate", "%.2f MB/s".format(stream.bytesPerSecond / 1e6))
        Item("Frames / key", "${stream.frames} / ${stream.keyFrames}")
        Item(
            "Callback max",
            "${stream.callbackMaxWindowUs} / ${stream.callbackMaxUs} µs",
            if (stream.callbackMaxUs < 5000) Ok else Bad,
        )
        if (stream.poolExhausted > 0) Item("Pool exhausted", stream.poolExhausted.toString(), Bad)

        Section("Live streaming (to the PC)")
        var ipText by remember { mutableStateOf(live.pcIp) }
        val ipValid = LiveSettings.isValidIpv4(ipText)
        OutlinedTextField(
            value = ipText,
            onValueChange = {
                ipText = it.trim()
                if (LiveSettings.isValidIpv4(ipText)) onPcIpChange(ipText)
            },
            label = { Text("PC IP (port ${LiveSettings.VIDEO_PORT})") },
            singleLine = true,
            isError = ipText.isNotEmpty() && !ipValid,
            enabled = !live.enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Live streaming", color = Color.White, modifier = Modifier.weight(1f))
            Switch(
                checked = live.enabled,
                onCheckedChange = onLiveStreamingChange,
                enabled = live.enabled || ipValid,
            )
        }
        Item("Network", live.network, if (live.network == "wifi") Ok else if (live.enabled) Bad else Neutral)
        if (live.enabled) {
            Item("Rate", "%.2f Mb/s, %d pkt/s".format(live.megabitsPerSecond, live.packetsPerSecond))
            Item("Frames sent", live.framesSent.toString())
            Item("Segment / SSRC", "${live.segment} / ${live.ssrc ?: "-"}")
            Item("Cb→send p95/max", "${live.latencyP95Us} / ${live.latencyMaxUs} µs", if (live.latencyP95Us < 5000) Ok else Bad)
            Item("Drops", live.drops.toString(), if (live.drops == 0L) Ok else Bad)
            if (live.framesNoNetwork > 0) Item("Not sent (no Wi-Fi)", live.framesNoNetwork.toString(), Bad)
            if (live.sendErrors > 0) Item("Send errors", live.sendErrors.toString(), Bad)
            if (live.noStartCode > 0) Item("No start code", live.noStartCode.toString(), Bad)
        }
        live.error?.let { Item("Error", it, Bad) }

        Section("Phone recording")
        Item(
            "State",
            if (recorder.recording) "recording" else "stopped",
            if (recorder.recording) Bad else Neutral,
        )
        recorder.sessionName?.let { Item("Folder", it) }
        Item("Written", "%.1f MB, %d frames".format(recorder.bytes / 1e6, recorder.frames))
        Item("Drops", recorder.drops.toString(), if (recorder.drops == 0L) Ok else Bad)
        Item("Free space", "%.1f GB".format(recorder.freeBytes / 1e9))
        recorder.error?.let { Item("Error", it, Bad) }

        CameraSection(camera)

        Section("Controls")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Pilot view", color = Color.White, modifier = Modifier.weight(1f))
            Switch(checked = pilotViewOn, onCheckedChange = onPilotViewChange)
        }
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = { onPhoneRecordingChange(!recorder.recording) },
            enabled = recorder.recording || stream.attached,
            colors = if (recorder.recording) ButtonDefaults.buttonColors(containerColor = Bad) else ButtonDefaults.buttonColors(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (recorder.recording) "Stop phone recording" else "Start phone recording")
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(6.dp))
    Text(title.uppercase(), color = Neutral, fontSize = 11.sp)
    HorizontalDivider(color = Color(0xFF37474F))
}

@Composable
private fun Item(label: String, value: String, valueColor: Color = Color.White) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
        Text(value, color = valueColor, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f))
    }
}

@Composable
private fun Placeholder(text: String) {
    Text(text, color = Neutral)
}

/** Drone camera, recording and gimbal (spec 7.9, 7.11). Actions go to [DroneCamera]. */
@Composable
private fun CameraSection(c: CameraState) {
    Section("Drone camera")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (name in PresetName.entries) {
            val selected = name == c.presetName
            Button(
                onClick = { DroneCamera.selectPreset(name) },
                enabled = !c.applying,
                colors = if (selected) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                modifier = Modifier.weight(1f),
            ) { Text(name.label) }
        }
    }
    // Only the values the aircraft reports (they depend on the camera state). Until the
    // ranges are read, the arrows are off; a preset value outside them shows in red.
    val isoOptions = c.isoRange.filter { isoValue(it) != null }
    Stepper("ISO", c.preset.iso, isoOptions, { isoValue(it)?.toString() ?: it.name }, !c.applying) { v ->
        DroneCamera.editPreset { it.copy(iso = v) }
    }
    val shutterOptions = c.shutterRange.filter { shutterLabel(it) != null }
    Stepper("Shutter", c.preset.shutter, shutterOptions, { shutterLabel(it) ?: it.name }, !c.applying) { v ->
        DroneCamera.editPreset { it.copy(shutter = v) }
    }
    if (isoOptions.isEmpty() || shutterOptions.isEmpty()) {
        Item("ISO / shutter", "range not read yet (connect the aircraft)", Warn)
    }
    val wbOptions = (CameraPreset.WB_MIN_K..CameraPreset.WB_MAX_K step CameraPreset.WB_STEP_K).toList()
    Stepper("White balance", c.preset.wbKelvin, wbOptions, { "$it K" }, !c.applying) { v ->
        DroneCamera.editPreset { it.copy(wbKelvin = v) }
    }
    Item("Colour", c.preset.color.name)
    FocusControls(c)
    Item("Anti-flicker", c.preset.antiFlicker.name.removePrefix("ANTI_FLICKER_"))
    Button(
        onClick = { DroneCamera.apply("button") },
        enabled = c.connected && !c.applying && !c.recording,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (c.applying) "Applying ${c.step ?: ""}" else "Apply preset") }
    Item(
        "Config",
        c.lastApply ?: "-",
        when {
            c.lastApply == null -> Neutral
            c.lastApply.startsWith("OK") -> Ok
            else -> Bad
        },
    )
    c.lastSteps.filter { !it.ok }.forEach {
        Item(
            "  ${it.step}. ${it.title}",
            if (it.unsupported) "not supported" else it.error ?: "failed",
            if (it.unsupported) Warn else Bad,
        )
    }
    Item("Band", c.band ?: "-")
    Item("Camera mode", c.cameraMode ?: "-", if (c.cameraMode == null || c.cameraMode == "VIDEO_NORMAL") Color.White else Bad)
    c.applied?.let { a ->
        Item("Video", "${a.optString("resolution", "-").removePrefix("RESOLUTION_")} ${a.optString("frame_rate", "").removePrefix("RATE_")}")
    }
    Item("Subtitles", when (c.subtitles) { null -> "-"; true -> "on"; false -> "off" })
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("Lock camera mode", color = Color.White, modifier = Modifier.weight(1f))
        Switch(checked = c.modeLock, onCheckedChange = { DroneCamera.setModeLock(it) })
    }

    Section("Drone recording (microSD)")
    Item(
        "State",
        if (c.recording) "recording %d:%02d".format(c.recordingTimeS / 60, c.recordingTimeS % 60) else "stopped",
        if (c.recording) Bad else Neutral,
    )
    Item("Storage", c.storage ?: "-")
    c.recordError?.let { Item("Error", it, Bad) }
    Button(
        onClick = { if (c.recording) DroneCamera.stopRecording() else DroneCamera.startRecording() },
        enabled = c.connected,
        colors = if (c.recording) ButtonDefaults.buttonColors(containerColor = Bad) else ButtonDefaults.buttonColors(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (c.recording) "Stop drone recording" else "Start drone recording") }
    Button(
        onClick = { DroneCamera.gimbalNadir() },
        enabled = c.connected,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Gimbal nadir (−90°)") }
    c.gimbal?.let { Item("Gimbal", it, if (it == "OK") Ok else Bad) }
}

/** "‹ value ›" selector over [options]; [enabled] false while a preset is being applied. */
@Composable
private fun <T> Stepper(label: String, value: T, options: List<T>, show: (T) -> String, enabled: Boolean, onChange: (T) -> Unit) {
    val i = options.indexOf(value)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
        Button(
            onClick = { onChange(options[if (i <= 0) 0 else i - 1]) },
            enabled = enabled && options.isNotEmpty() && i != 0,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            modifier = Modifier.width(36.dp).height(32.dp),
        ) { Text("‹") }
        Text(
            show(value),
            color = if (i < 0) Bad else Color.White,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.4f).padding(horizontal = 6.dp),
        )
        Button(
            onClick = { onChange(options[if (i < 0) 0 else minOf(i + 1, options.size - 1)]) },
            enabled = enabled && options.isNotEmpty() && i != options.size - 1,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            modifier = Modifier.width(36.dp).height(32.dp),
        ) { Text("›") }
    }
}

/**
 * Focus of the selected preset: Auto (AF), or manual held at a lens position. "Lock here"
 * keeps the lens where it is now (typically where AF left it); a typed position moves it; to
 * refocus, go back to Auto, then lock again. These act on the drone at once and are saved
 * in the preset.
 */
@Composable
private fun FocusControls(c: CameraState) {
    val manual = c.preset.focus == CameraFocusMode.MANUAL
    val enabled = c.connected && !c.applying && !c.recording
    val off = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("Focus", color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
        Button(
            onClick = { DroneCamera.setFocusAuto() },
            enabled = enabled && manual,
            colors = if (manual) off else ButtonDefaults.buttonColors(),
            modifier = Modifier.weight(0.25f).height(32.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) { Text("Auto", fontSize = 12.sp) }
        Button(
            onClick = { DroneCamera.lockFocusHere() },
            enabled = enabled && !manual,
            colors = if (manual) ButtonDefaults.buttonColors() else off,
            modifier = Modifier.weight(0.3f).height(32.dp).padding(start = 6.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) { Text(if (manual) "Manual" else "Lock here", fontSize = 12.sp) }
    }
    val ring = c.preset.focusRing
    if (manual && ring != null) {
        // Typed position; the field returns to the value actually set (clamped to the limits).
        var text by remember(ring) { mutableStateOf(ring.toString()) }
        val typed = text.toIntOrNull()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val submit = {
            if (typed != null && typed != ring) DroneCamera.setFocusRing(typed)
            keyboard?.hide()
            focusManager.clearFocus()
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Manual position", color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter(Char::isDigit).take(6) },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(0.3f),
            )
            Button(
                onClick = { submit() },
                enabled = enabled && typed != null && typed != ring,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                modifier = Modifier.weight(0.25f).height(32.dp).padding(start = 6.dp),
            ) { Text("Set", fontSize = 12.sp) }
        }
    }
    val limits = if (c.focusRingMin != null && c.focusRingMax != null) " (${c.focusRingMin}–${c.focusRingMax})" else ""
    Item("Lens now", "${c.focusModeNow ?: "-"} ${c.focusRingNow ?: "-"}$limits")
    c.focusError?.let { Item("Focus", it, Bad) }
}

/** ISO_400 -> 400; null for AUTO, FIXED and other non-numeric values. */
private fun isoValue(iso: CameraISO): Int? = iso.name.removePrefix("ISO_").toIntOrNull()

/** SHUTTER_SPEED1_1000 -> "1/1000"; null for values that are not 1/n s. */
private fun shutterLabel(s: CameraShutterSpeed): String? =
    s.name.removePrefix("SHUTTER_SPEED1_").takeIf { it != s.name && it.all(Char::isDigit) }?.let { "1/$it" }
