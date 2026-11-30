package com.rufino.djirelay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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

// ---------------------------------------------------------------- palette

private val Ok = Color(0xFF81C784)
private val Bad = Color(0xFFE57373)
private val Warn = Color(0xFFFFD54F)
private val Neutral = Color(0xFF9AA7B0)
private val Accent = Color(0xFF4DB6AC)
private val RecRed = Color(0xFFD84343)
private val PanelBg = Color(0xFF101417)
private val CardBg = Color(0xFF192024)
private val CardBorder = Color(0xFF263238)
private val ControlBg = Color(0xFF2B353B)

/** White normally, yellow on the low-battery warning, red on the serious one. */
private fun batteryColor(b: BatteryState): Color = when {
    b.seriousLow -> Bad
    b.low -> Warn
    else -> Color.White
}

private enum class Tab(val label: String) { FLIGHT("Flight"), CAMERA("Camera"), SYSTEM("System") }

// ---------------------------------------------------------------- screen

/** Control panel (tabs) on the left, pilot view with its overlay on the right. */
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
    var tab by rememberSaveable { mutableStateOf(Tab.FLIGHT) }
    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .width(340.dp)
                    .fillMaxHeight()
                    .background(PanelBg)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Header(state, live, camera)
                Spacer(Modifier.height(8.dp))
                Tabs(tab) { tab = it }
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tab) {
                        Tab.FLIGHT -> FlightTab(
                            state, stream, recorder, live, battery, camera,
                            onPcIpChange, onLiveStreamingChange, pilotViewOn, onPilotViewChange, onPhoneRecordingChange,
                        )
                        Tab.CAMERA -> CameraTab(camera)
                        Tab.SYSTEM -> SystemTab(state, stream, recorder, live, locationGranted)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
            PilotArea(state, live, battery, camera, pilotViewOn, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun Header(state: SdkState, live: LiveState, camera: CameraState) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("DJI Relay", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        StatusDot("Drone", state.aircraftConnected)
        Spacer(Modifier.width(8.dp))
        StatusDot("PC", live.enabled && live.network == "wifi", warn = live.enabled && live.network != "wifi")
        if (camera.recording) {
            Spacer(Modifier.width(8.dp))
            Chip("REC", RecRed)
        }
    }
}

@Composable
private fun Tabs(selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CardBg)
            .padding(3.dp),
    ) {
        for (t in Tab.entries) {
            val on = t == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) ControlBg else Color.Transparent)
                    .clickable { onSelect(t) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(t.label, color = if (on) Color.White else Neutral, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

// ---------------------------------------------------------------- pilot view

@Composable
private fun PilotArea(
    state: SdkState,
    live: LiveState,
    battery: BatteryState,
    camera: CameraState,
    pilotViewOn: Boolean,
    modifier: Modifier,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        val canShow = state.aircraftConnected && state.cameraIndex != ComponentIndexType.UNKNOWN
        when {
            !pilotViewOn -> Placeholder("Pilot view off")
            !canShow -> Placeholder("Waiting for the drone camera")
            else -> PilotView(cameraIndex = state.cameraIndex, modifier = Modifier.fillMaxSize())
        }
        // Overlay: DJI Fly is closed while the app runs, so battery and state show here.
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverlayText("Battery  ${battery.text()}", batteryColor(battery))
            Spacer(Modifier.weight(1f))
            if (live.enabled) {
                Chip(if (live.network == "wifi") "LIVE" else "NO WI-FI", if (live.network == "wifi") Ok else Warn)
                Spacer(Modifier.width(6.dp))
            }
            if (camera.recording) {
                Chip("REC %d:%02d".format(camera.recordingTimeS / 60, camera.recordingTimeS % 60), RecRed)
            }
        }
    }
}

@Composable
private fun OverlayText(text: String, color: Color) {
    Text(
        text,
        color = color,
        fontSize = 15.sp,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

// ---------------------------------------------------------------- flight tab

@Composable
private fun FlightTab(
    state: SdkState,
    stream: StreamStats,
    recorder: RecorderState,
    live: LiveState,
    battery: BatteryState,
    camera: CameraState,
    onPcIpChange: (String) -> Unit,
    onLiveStreamingChange: (Boolean) -> Unit,
    pilotViewOn: Boolean,
    onPilotViewChange: (Boolean) -> Unit,
    onPhoneRecordingChange: (Boolean) -> Unit,
) {
    Card("Drone") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(battery.percent?.let { "$it %" } ?: "-", color = batteryColor(battery), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                Text("battery", color = Neutral, fontSize = 11.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(battery.voltageMv?.let { "%.2f V".format(it / 1000.0) } ?: "-", color = Color.White, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                Text(battery.remainingFlightS?.takeIf { it > 0 }?.let { "~${(it + 30) / 60} min left" } ?: "flight time -", color = Neutral, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Item("Aircraft", if (state.aircraftConnected) state.productType ?: "connected" else "disconnected", if (state.aircraftConnected) Ok else Bad)
        Item("Remote controller", if (state.rcConnected) "connected" else "disconnected", if (state.rcConnected) Ok else Bad)
        Item("Video", if (stream.attached) "${stream.width}×${stream.height} · ${stream.framesPerSecond} fps" else "not receiving", if (stream.attached) Color.White else Neutral)
    }

    Card("Live streaming to the PC") {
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
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow("Live streaming", live.enabled, enabled = live.enabled || ipValid, onChange = onLiveStreamingChange)
        if (live.enabled) {
            Item("Network", if (live.network == "wifi") "Wi-Fi" else live.network, if (live.network == "wifi") Ok else Bad)
            Item("Sending", "%.1f Mb/s · %d pkt/s".format(live.megabitsPerSecond, live.packetsPerSecond))
            Item("Frames sent", live.framesSent.toString())
            Item("Dropped", live.drops.toString(), if (live.drops == 0L) Ok else Bad)
            if (live.framesNoNetwork > 0) Item("Not sent (no Wi-Fi)", live.framesNoNetwork.toString(), Bad)
        }
        live.error?.let { Item("Error", it, Bad) }
    }

    Card("Drone recording (microSD)") {
        var confirmStop by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (camera.recording) "%d:%02d".format(camera.recordingTimeS / 60, camera.recordingTimeS % 60) else "stopped",
                color = if (camera.recording) RecRed else Neutral,
                fontSize = if (camera.recording) 22.sp else 15.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
        Item("Storage", camera.storage ?: "-")
        camera.recordError?.let { Item("Error", it, Bad) }
        Spacer(Modifier.height(4.dp))
        BigButton(
            text = if (camera.recording) "Stop drone recording" else "Start drone recording",
            color = RecRed,
            enabled = camera.connected,
            filled = !camera.recording,
        ) { if (camera.recording) confirmStop = true else DroneCamera.startRecording() }
        if (confirmStop) {
            AlertDialog(
                onDismissRequest = { confirmStop = false },
                title = { Text("Stop the drone recording?") },
                text = { Text("The 4K recording on the microSD stops now.") },
                confirmButton = {
                    TextButton(onClick = { confirmStop = false; DroneCamera.stopRecording() }) { Text("Stop", color = RecRed) }
                },
                dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep recording") } },
            )
        }
    }

    Card("Gimbal and view") {
        OutlinedButton(
            onClick = { DroneCamera.gimbalNadir() },
            enabled = camera.connected,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Point the camera down (−90°)") }
        camera.gimbal?.let { Item("Gimbal", it, if (it == "OK") Ok else Bad) }
        SwitchRow("Pilot view", pilotViewOn, onChange = onPilotViewChange)
    }

    Card("Phone recording") {
        Item("State", if (recorder.recording) "recording" else "stopped", if (recorder.recording) RecRed else Neutral)
        if (recorder.recording) Item("Written", "%.1f MB · %d frames".format(recorder.bytes / 1e6, recorder.frames))
        Item("Free space", "%.1f GB".format(recorder.freeBytes / 1e9))
        recorder.error?.let { Item("Error", it, Bad) }
        Spacer(Modifier.height(4.dp))
        BigButton(
            text = if (recorder.recording) "Stop phone recording" else "Start phone recording",
            color = Accent,
            enabled = recorder.recording || stream.attached,
            filled = !recorder.recording,
        ) { onPhoneRecordingChange(!recorder.recording) }
    }
}

// ---------------------------------------------------------------- camera tab

/** Drone camera (spec 7.9): preset, exposure, focus, apply and the applied state. */
@Composable
private fun CameraTab(c: CameraState) {
    Card("Preset") {
        Segmented(
            options = PresetName.entries,
            selected = c.presetName,
            label = { it.label },
            enabled = !c.applying,
        ) { DroneCamera.selectPreset(it) }
    }

    Card("Exposure and colour") {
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
            Item("ISO / shutter", "range not read yet", Warn)
        }
        val wbOptions = (CameraPreset.WB_MIN_K..CameraPreset.WB_MAX_K step CameraPreset.WB_STEP_K).toList()
        Stepper("White balance", c.preset.wbKelvin, wbOptions, { "$it K" }, !c.applying) { v ->
            DroneCamera.editPreset { it.copy(wbKelvin = v) }
        }
        Item("Colour", c.preset.color.name)
        Item("Anti-flicker", c.preset.antiFlicker.name.removePrefix("ANTI_FLICKER_"))
    }

    Card("Focus") { FocusControls(c) }

    Card("Apply") {
        BigButton(
            text = if (c.applying) "Applying ${c.step ?: ""}" else "Apply preset",
            color = Accent,
            enabled = c.connected && !c.applying && !c.recording,
        ) { DroneCamera.apply("button") }
        if (c.recording) Text("Not while the drone is recording", color = Neutral, fontSize = 12.sp)
        Item(
            "Result",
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
    }

    Card("On the drone") {
        Item("Band", c.band ?: "-")
        Item("Camera mode", c.cameraMode ?: "-", if (c.cameraMode == null || c.cameraMode == "VIDEO_NORMAL") Color.White else Bad)
        c.applied?.let { a ->
            Item("Video", "${a.optString("resolution", "-").removePrefix("RESOLUTION_")} ${a.optString("frame_rate", "").removePrefix("RATE_")}")
        }
        Item("Subtitles", when (c.subtitles) { null -> "-"; true -> "on"; false -> "off" })
        SwitchRow("Lock camera mode", c.modeLock, onChange = { DroneCamera.setModeLock(it) })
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
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        SegmentButton("Auto", selected = !manual, enabled = enabled && manual, modifier = Modifier.weight(1f)) {
            DroneCamera.setFocusAuto()
        }
        SegmentButton(if (manual) "Manual" else "Lock here", selected = manual, enabled = enabled && !manual, modifier = Modifier.weight(1f)) {
            DroneCamera.lockFocusHere()
        }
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
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Position", color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.35f))
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter(Char::isDigit).take(6) },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(0.4f),
            )
            Button(
                onClick = { submit() },
                enabled = enabled && typed != null && typed != ring,
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.weight(0.25f).height(40.dp).padding(start = 6.dp),
            ) { Text("Set", fontSize = 13.sp) }
        }
    }
    val limits = if (c.focusRingMin != null && c.focusRingMax != null) " (${c.focusRingMin}–${c.focusRingMax})" else ""
    Item("Lens now", "${c.focusModeNow ?: "-"} ${c.focusRingNow ?: "-"}$limits")
    c.focusError?.let { Item("Focus", it, Bad) }
}

// ---------------------------------------------------------------- system tab

@Composable
private fun SystemTab(
    state: SdkState,
    stream: StreamStats,
    recorder: RecorderState,
    live: LiveState,
    locationGranted: Boolean,
) {
    Card("SDK") {
        Item("Init", state.initEvent ?: "not started", if (state.initEvent == "INITIALIZE_COMPLETE") Ok else Neutral)
        Item(
            "Registration",
            when {
                state.registered -> "registered"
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
    }
    Card("Aircraft and remote controller") {
        Item("Product", state.productType ?: "-")
        Item("Product id", state.productId?.toString() ?: "-")
        Item("Aircraft firmware", state.aircraftFirmware ?: "-")
        Item("RC firmware", state.rcFirmware ?: "-")
        Item("RC firmware target", state.rcFirmwareTarget ?: "-")
    }
    Card("Camera stream") {
        Item("Available", if (state.availableCameras.isEmpty()) "-" else state.availableCameras.joinToString())
        Item("Using", state.cameraIndex.name)
        Item("Listener", if (stream.attached) "receiving" else "not attached", if (stream.attached) Ok else Neutral)
        Item("Codec", stream.mime ?: "-")
        Item("Format", if (stream.width > 0) "${stream.width}×${stream.height} @ ${stream.frameRate}" else "-")
        Item("Frames/s", stream.framesPerSecond.toString())
        Item("Rate", "%.2f MB/s".format(stream.bytesPerSecond / 1e6))
        Item("Frames / key", "${stream.frames} / ${stream.keyFrames}")
        Item("Callback max", "${stream.callbackMaxWindowUs} / ${stream.callbackMaxUs} µs", if (stream.callbackMaxUs < 5000) Ok else Bad)
        if (stream.poolExhausted > 0) Item("Pool exhausted", stream.poolExhausted.toString(), Bad)
    }
    Card("Live sender") {
        Item("Segment / SSRC", "${live.segment} / ${live.ssrc ?: "-"}")
        Item("Cb→send p95/max", "${live.latencyP95Us} / ${live.latencyMaxUs} µs", if (live.latencyP95Us < 5000) Ok else Bad)
        Item("Send errors", live.sendErrors.toString(), if (live.sendErrors == 0L) Color.White else Bad)
        Item("No start code", live.noStartCode.toString(), if (live.noStartCode == 0L) Color.White else Bad)
        Item("Parameter sets added", live.insertedParameterSets.toString())
        Item("Timestamp re-anchors", live.timestampReanchors.toString())
    }
    Card("Phone recording") {
        recorder.sessionName?.let { Item("Folder", it) }
        Item("Written", "%.1f MB, %d frames".format(recorder.bytes / 1e6, recorder.frames))
        Item("Drops", recorder.drops.toString(), if (recorder.drops == 0L) Ok else Bad)
    }
}

// ---------------------------------------------------------------- building blocks

@Composable
private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CardBg)
            .border(1.dp, CardBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(title.uppercase(), color = Neutral, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
        Spacer(Modifier.height(3.dp))
        content()
    }
}

@Composable
private fun Item(label: String, value: String, valueColor: Color = Color.White) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
        Text(value, color = valueColor, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun StatusDot(label: String, ok: Boolean, warn: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Ok else if (warn) Warn else Bad))
        Spacer(Modifier.width(4.dp))
        Text(label, color = Neutral, fontSize = 12.sp)
    }
}

@Composable
private fun Chip(text: String, color: Color) {
    Text(
        text,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.85f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Main action: filled in [color], or outlined in it (e.g. "Stop ..."). */
@Composable
private fun BigButton(text: String, color: Color, enabled: Boolean, filled: Boolean = true, onClick: () -> Unit) {
    if (filled) {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = if (color == Accent) Color.Black else Color.White),
            modifier = Modifier.fillMaxWidth().height(46.dp),
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(10.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, color),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
            modifier = Modifier.fillMaxWidth().height(46.dp),
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun SegmentButton(text: String, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) Accent else ControlBg,
            contentColor = if (selected) Color.Black else Color.White,
            // A selected option stays highlighted even when it cannot be pressed again.
            disabledContainerColor = if (selected) Accent.copy(alpha = 0.75f) else ControlBg.copy(alpha = 0.5f),
            disabledContentColor = if (selected) Color.Black else Neutral,
        ),
        contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = modifier.height(40.dp),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, enabled: Boolean, onSelect: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        for (o in options) {
            SegmentButton(label(o), selected = o == selected, enabled = enabled && o != selected, modifier = Modifier.weight(1f)) {
                onSelect(o)
            }
        }
    }
}

/** "‹ value ›" selector over [options]; [enabled] false while a preset is being applied. */
@Composable
private fun <T> Stepper(label: String, value: T, options: List<T>, show: (T) -> String, enabled: Boolean, onChange: (T) -> Unit) {
    val i = options.indexOf(value)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, color = Neutral, fontSize = 13.sp, modifier = Modifier.weight(0.4f))
        StepButton("‹", enabled && options.isNotEmpty() && i != 0) { onChange(options[if (i <= 0) 0 else i - 1]) }
        Text(
            show(value),
            color = if (i < 0) Bad else Color.White,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.4f).padding(horizontal = 6.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        StepButton("›", enabled && options.isNotEmpty() && i != options.size - 1) {
            onChange(options[if (i < 0) 0 else minOf(i + 1, options.size - 1)])
        }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ControlBg, contentColor = Color.White),
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.width(40.dp).height(34.dp),
    ) { Text(text, fontSize = 18.sp) }
}

@Composable
private fun Placeholder(text: String) {
    Text(text, color = Neutral)
}

/** ISO_400 -> 400; null for AUTO, FIXED and other non-numeric values. */
private fun isoValue(iso: CameraISO): Int? = iso.name.removePrefix("ISO_").toIntOrNull()

/** SHUTTER_SPEED1_1000 -> "1/1000"; null for values that are not 1/n s. */
private fun shutterLabel(s: CameraShutterSpeed): String? =
    s.name.removePrefix("SHUTTER_SPEED1_").takeIf { it != s.name && it.all(Char::isDigit) }?.let { "1/$it" }
