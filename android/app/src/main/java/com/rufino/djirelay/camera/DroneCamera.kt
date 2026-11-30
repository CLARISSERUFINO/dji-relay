package com.rufino.djirelay.camera

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.rufino.djirelay.net.MessageBus
import com.rufino.djirelay.sdk.SdkController
import com.rufino.djirelay.sdk.SdkController.TAG
import com.rufino.djirelay.telemetry.TelemetryCollector
import dji.sdk.keyvalue.key.AirLinkKey
import dji.sdk.keyvalue.key.CameraKey
import dji.sdk.keyvalue.key.DJIActionKeyInfo
import dji.sdk.keyvalue.key.DJIKeyInfo
import dji.sdk.keyvalue.key.GimbalKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.value.airlink.FrequencyBand
import dji.sdk.keyvalue.value.camera.CameraExposureMode
import dji.sdk.keyvalue.value.camera.CameraFocusMode
import dji.sdk.keyvalue.value.camera.CameraMode
import dji.sdk.keyvalue.value.camera.CameraStorageInfos
import dji.sdk.keyvalue.value.camera.CameraWhiteBalanceInfo
import dji.sdk.keyvalue.value.camera.CameraWhiteBalanceMode
import dji.sdk.keyvalue.value.camera.VideoCodecFormat
import dji.sdk.keyvalue.value.camera.VideoFileFormat
import dji.sdk.keyvalue.value.camera.VideoFrameRate
import dji.sdk.keyvalue.value.camera.VideoResolution
import dji.sdk.keyvalue.value.camera.VideoResolutionFrameRate
import dji.sdk.keyvalue.value.gimbal.GimbalAngleRotation
import dji.sdk.keyvalue.value.gimbal.GimbalAngleRotationMode
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Drone camera, radio band and gimbal (spec 7.9), and the microSD recording. The app
 * only configures the drone; it never sends flight commands.
 *
 * - [apply]: the configuration state machine, one step after another, each with its
 *   completion callback and a timeout. Run on every aircraft connection and by the
 *   "Apply preset" button. Ends with a read-back sent as `camera_config_applied`.
 * - A read-back every 30 s while the aircraft is connected: `camera_config_snapshot`.
 * - Camera mode lock: `KeyCameraMode` is listened to; every change is sent as
 *   `camera_mode_changed`, and with the lock on the mode is set back to VIDEO_NORMAL.
 * - Recording on the microSD, started and stopped only by the user.
 * - Gimbal to nadir, only by the user.
 */
object DroneCamera {

    private const val STEP_TIMEOUT_MS = 5_000L
    private const val CONNECT_DELAY_MS = 3_000L
    private const val SNAPSHOT_PERIOD_MS = 30_000L
    private const val RETRY_DELAY_MS = 1_000L
    // A band change takes a few seconds: KeyFrequencyBand reports the new band right after
    // the set, then BAND_MULTI for a moment, then the new band again (F5b bench). The step
    // waits until the new band has been reported for BAND_STABLE_MS without a break.
    private const val BAND_STABLE_MS = 3_000L
    private const val BAND_SETTLE_MS = 15_000L
    private const val BAND_POLL_MS = 250L
    /** After a connection the camera keys answer REQUEST_HANDLER_NOT_FOUND for a few seconds (F5). */
    private const val CAMERA_READY_TIMEOUT_MS = 20_000L

    /** Accepted frame rates for 4K/60, in order of preference (spec 7.9 step 4). */
    private val FRAME_RATES = listOf(VideoFrameRate.RATE_60FPS, VideoFrameRate.RATE_PRECISE_60FPS, VideoFrameRate.RATE_59FPS)

    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private lateinit var store: CameraPresetStore
    private lateinit var scope: CoroutineScope
    private var applyJob: Job? = null
    private var focusJob: Job? = null
    @Volatile private var started = false

    /** True from the user's stop request until KeyIsRecording turns false. */
    @Volatile private var stopRequested = false

    /** Last camera_config_applied (config, steps, reason), sent again when live streaming starts. */
    @Volatile private var lastApplied: Triple<JSONObject, List<StepResult>, String>? = null

    /** Codec requested in the last apply: KeyVideoCodecFormat cannot be read back (set only). */
    @Volatile private var codecSet: String? = null
    @Volatile private var codecSetOk: Boolean? = null

    fun init(context: Context) {
        store = CameraPresetStore(context.applicationContext)
        val name = store.selected
        _state.update { it.copy(presetName = name, preset = store.load(name), modeLock = store.modeLock) }
    }

    /** Called once the app is registered (keys can be listened to from then on). */
    fun start(appScope: CoroutineScope) {
        if (started) return
        started = true
        scope = appScope
        listenKeys()
        scope.launch {
            SdkController.state.map { it.aircraftConnected }.distinctUntilChanged().collect { connected ->
                _state.update { it.copy(connected = connected) }
                if (connected) {
                    listenKeys()  // keys subscribed before the connection only report later changes
                    delay(CONNECT_DELAY_MS)
                    waitCameraReady()
                    readRanges()
                    apply("aircraft connected")
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(SNAPSHOT_PERIOD_MS)
                if (_state.value.connected && applyJob?.isActive != true) {
                    sendConfig("camera_config_snapshot", readBack(), null, "periodic")
                }
            }
        }
    }

    // ------------------------------------------------------------------ preset (UI)

    fun selectPreset(name: PresetName) {
        store.selected = name
        _state.update { it.copy(presetName = name, preset = store.load(name)) }
    }

    fun editPreset(edit: (CameraPreset) -> CameraPreset) {
        val s = _state.value
        val p = edit(s.preset)
        store.save(s.presetName, p)
        _state.update { it.copy(preset = p) }
    }

    // ------------------------------------------------------------------ focus (UI)
    // Focus acts on the drone at once (the effect is judged on the live image) and is
    // saved in the selected preset, which applies it again (step 10). Not while recording
    // or applying, like the preset itself.

    /** Manual focus held where the lens is now (typically where AF left it). */
    fun lockFocusHere() = focusAction("focus locked") {
        val ring = get(CameraKey.KeyCameraFocusRingValue)
        set(CameraKey.KeyCameraFocusMode, CameraFocusMode.MANUAL)
        set(CameraKey.KeyCameraFocusRingValue, ring)
        editPreset { it.copy(focus = CameraFocusMode.MANUAL, focusRing = ring) }
    }

    /** Manual focus moved to [ring] (clamped to the aircraft's limits). */
    fun setFocusRing(ring: Int) = focusAction("focus moved") {
        val s = _state.value
        val v = ring.coerceIn(s.focusRingMin ?: ring, s.focusRingMax ?: ring)
        set(CameraKey.KeyCameraFocusRingValue, v)
        editPreset { it.copy(focus = CameraFocusMode.MANUAL, focusRing = v) }
    }

    /** Back to autofocus (the manual position stays saved for the next lock). */
    fun setFocusAuto() = focusAction("focus auto") {
        set(CameraKey.KeyCameraFocusMode, CameraFocusMode.AF)
        editPreset { it.copy(focus = CameraFocusMode.AF) }
    }

    private fun focusAction(reason: String, block: suspend () -> Unit) {
        val s = _state.value
        if (!s.connected || s.recording || applyJob?.isActive == true || focusJob?.isActive == true) return
        focusJob = scope.launch {
            val r = runCatching { block() }
            val error = r.exceptionOrNull()?.let { e ->
                if ((e as? DjiCallException)?.code == UNSUPPORTED) "not supported by the aircraft" else e.message
            }
            if (error != null) Log.w(TAG, "camera: $reason failed: $error") else Log.i(TAG, "camera: $reason")
            _state.update { it.copy(focusError = error) }
            sendConfig("camera_config_snapshot", readBack(), null, reason)
        }
    }

    fun setModeLock(on: Boolean) {
        store.modeLock = on
        _state.update { it.copy(modeLock = on) }
        Log.i(TAG, "camera: mode lock ${if (on) "on" else "off"}")
        if (on) enforceMode()
    }

    // ------------------------------------------------------------------ state machine (7.9)

    /** Applies the selected preset (spec 7.9). Ignored while recording or already applying. */
    fun apply(reason: String) {
        val s = _state.value
        if (!s.connected) return
        if (s.recording) {
            Log.w(TAG, "camera: apply ($reason) refused while recording")
            _state.update { it.copy(lastApply = "not applied: recording") }
            return
        }
        if (applyJob?.isActive == true) return
        applyJob = scope.launch { runApply(reason, s.presetName, s.preset) }
    }

    private suspend fun runApply(reason: String, name: PresetName, p: CameraPreset) {
        Log.i(TAG, "camera: applying preset $name ($reason): $p")
        _state.update { it.copy(applying = true, step = null) }
        val steps = mutableListOf<StepResult>()

        suspend fun step(n: Int, title: String, block: suspend () -> String?) {
            _state.update { it.copy(step = "$n. $title") }
            var r = runCatching { block() }
            // Right after a connection some handlers are not ready yet (seen in F4a for the gimbal).
            if (r.isFailure) {
                delay(RETRY_DELAY_MS)
                r = runCatching { block() }
            }
            val res = r.fold(
                onSuccess = { StepResult(n, title, it, ok = true) },
                onFailure = {
                    // The aircraft does not handle the key (Mini 3 Pro: codec, F5): not a failure of the preset.
                    val unsupported = (it as? DjiCallException)?.code == UNSUPPORTED
                    StepResult(n, title, null, ok = false, error = it.message, unsupported = unsupported)
                },
            )
            steps += res
            when {
                res.ok -> Log.i(TAG, "camera: step $n $title -> ${res.value}")
                res.unsupported -> Log.w(TAG, "camera: step $n $title not supported by the aircraft: ${res.error}")
                else -> Log.w(TAG, "camera: step $n $title failed: ${res.error}")
            }
        }

        step(1, "radio band") {
            val range = get(AirLinkKey.KeyFrequencyBandRange)
            val before = runCatching { get(AirLinkKey.KeyFrequencyBand) }.getOrNull()
            val result = if (FrequencyBand.BAND_5_DOT_8G !in range) {
                "not offered, unchanged"
            } else if (before == FrequencyBand.BAND_5_DOT_8G) {
                "BAND_5_DOT_8G (already set)"
            } else {
                ensure(AirLinkKey.KeyFrequencyBand, FrequencyBand.BAND_5_DOT_8G)
                waitBand(FrequencyBand.BAND_5_DOT_8G)
                "BAND_5_DOT_8G"
            }
            MessageBus.event("airlink_band") { o ->
                o.put("range", JSONArray(range.map { it.name }))
                o.put("result", result)
            }
            "$result (range ${range.joinToString { it.name }})"
        }
        step(2, "camera mode") { ensure(CameraKey.KeyCameraMode, CameraMode.VIDEO_NORMAL) }
        step(3, "video codec") {
            codecSet = null
            codecSetOk = false
            set(CameraKey.KeyVideoCodecFormat, VideoCodecFormat.H265)
            codecSet = VideoCodecFormat.H265.name
            codecSetOk = true
            "H265 (set only, not readable)"
        }
        step(4, "resolution and frame rate") {
            val range = get(CameraKey.KeyVideoResolutionFrameRateRange)
            val choice = FRAME_RATES.firstNotNullOfOrNull { fr ->
                range.firstOrNull { it.resolution == VideoResolution.RESOLUTION_3840x2160 && it.frameRate == fr }
            } ?: error("3840x2160 at 60 fps not offered: ${range.joinToString { "${it.resolution}@${it.frameRate}" }}")
            val wanted = VideoResolutionFrameRate(choice.resolution, choice.frameRate)
            val text = "${choice.resolution.name} ${choice.frameRate.name}"
            runCatching { set(CameraKey.KeyVideoResolutionFrameRate, wanted) }.onFailure { e ->
                val now = get(CameraKey.KeyVideoResolutionFrameRate)
                if (now.resolution != choice.resolution || now.frameRate != choice.frameRate) throw e
                return@step "$text (already set)"
            }
            text
        }
        step(5, "file format") { ensure(CameraKey.KeyVideoFileFormat, VideoFileFormat.MP4) }
        step(6, "exposure mode") { ensure(CameraKey.KeyExposureMode, CameraExposureMode.MANUAL) }
        step(7, "ISO and shutter") {
            // Each is set on its own: a value the aircraft refuses does not hold back the other.
            val iso = runCatching {
                val range = runCatching { get(CameraKey.KeyISORange) }.getOrNull()
                require(range == null || p.iso in range) { "${p.iso} not accepted (${rangeText(range)})" }
                ensure(CameraKey.KeyISO, p.iso)
            }
            val shutter = runCatching {
                val range = runCatching { get(CameraKey.KeyShutterSpeedRange) }.getOrNull()
                require(range == null || p.shutter in range) { "${p.shutter} not accepted (${rangeText(range)})" }
                ensure(CameraKey.KeyShutterSpeed, p.shutter)
            }
            val text = listOf(iso, shutter).joinToString(" ") { r -> r.getOrElse { it.message ?: "failed" } }
            if (iso.isFailure || shutter.isFailure) throw IllegalStateException(text)
            text
        }
        step(8, "white balance") {
            val text = "MANUAL ${p.wbKelvin} K"
            runCatching { set(CameraKey.KeyWhiteBalance, CameraWhiteBalanceInfo(CameraWhiteBalanceMode.MANUAL, p.wbKelvin / 100)) }
                .onFailure { e ->
                    val now = get(CameraKey.KeyWhiteBalance)
                    if (now.whiteBalanceMode != CameraWhiteBalanceMode.MANUAL || now.colorTemperature != p.wbKelvin / 100) throw e
                    return@step "$text (already set)"
                }
            text
        }
        step(9, "colour") {
            val range = get(CameraKey.KeyCameraColorRange)
            require(p.color in range) { "${p.color} not in ${range.joinToString { it.name }}" }
            ensure(CameraKey.KeyCameraColor, p.color)
        }
        step(10, "focus and anti-flicker") {
            // Anti-flicker first, so that a focus mode the aircraft refuses does not leave it unset.
            val flicker = ensure(CameraKey.KeyAntiFlicker, p.antiFlicker)
            val focus = ensure(CameraKey.KeyCameraFocusMode, p.focus)
            val ring = if (p.focus == CameraFocusMode.MANUAL && p.focusRing != null) {
                " at ${ensure(CameraKey.KeyCameraFocusRingValue, p.focusRing)}"
            } else {
                ""
            }
            "$focus$ring $flicker"
        }
        step(11, "subtitles") {
            // The Mini 3 Pro does not answer KeySubtitlesSettable but does answer
            // KeyCameraVideoCaptionEnabled (F5): only a "false" answer stops the step.
            val settable = runCatching { get(CameraKey.KeySubtitlesSettable) }.getOrNull()
            if (settable == false) {
                "not settable"
            } else {
                ensure(CameraKey.KeyCameraVideoCaptionEnabled, true)
                if (settable == null) "enabled (KeySubtitlesSettable not answered)" else "enabled"
            }
        }

        // 12. Read back everything -> camera_config_applied.
        _state.update { it.copy(step = "12. read back") }
        val back = readBack()
        val failed = steps.count { !it.ok && !it.unsupported }
        val unsupported = steps.count { it.unsupported }
        sendConfig("camera_config_applied", back, steps, reason)
        lastApplied = Triple(back, steps.toList(), reason)
        val summary = buildString {
            append(if (failed == 0) "OK" else "$failed step(s) failed")
            if (unsupported > 0) append(", $unsupported not supported")
            append(" (${name.label})")
        }
        Log.i(TAG, "camera: preset $name applied: $summary")
        readRanges()  // the ranges depend on the camera state just set
        _state.update { it.copy(applying = false, step = null, lastApply = summary, lastSteps = steps) }
        TelemetryCollector.snapshot("camera preset applied")
    }

    /** Reads back the configuration (spec 7.9 step 12). Fields that cannot be read are left out. */
    private suspend fun readBack(): JSONObject {
        val o = JSONObject()
        suspend fun field(name: String, read: suspend () -> Any?) {
            runCatching { read() }.onSuccess { o.put(name, it ?: JSONObject.NULL) }
        }
        field("band") { get(AirLinkKey.KeyFrequencyBand).name }
        field("camera_mode") { get(CameraKey.KeyCameraMode).name }
        field("resolution") { get(CameraKey.KeyVideoResolutionFrameRate).resolution?.name }
        field("frame_rate") { get(CameraKey.KeyVideoResolutionFrameRate).frameRate?.name }
        field("file_format") { get(CameraKey.KeyVideoFileFormat).name }
        field("exposure_mode") { get(CameraKey.KeyExposureMode).name }
        field("iso") { get(CameraKey.KeyISO).name }
        field("shutter") { get(CameraKey.KeyShutterSpeed).name }
        runCatching { get(CameraKey.KeyWhiteBalance) }.onSuccess { wb ->
            o.put("wb_mode", wb.whiteBalanceMode?.name ?: JSONObject.NULL)
            o.put("wb_kelvin", wb.colorTemperature?.let { it * 100 } ?: JSONObject.NULL)
        }
        field("color") { get(CameraKey.KeyCameraColor).name }
        field("focus_mode") { get(CameraKey.KeyCameraFocusMode).name }
        field("focus_ring") { get(CameraKey.KeyCameraFocusRingValue) }
        field("anti_flicker") { get(CameraKey.KeyAntiFlicker).name }
        field("subtitles_settable") { get(CameraKey.KeySubtitlesSettable) }
        field("subtitles") { get(CameraKey.KeyCameraVideoCaptionEnabled) }
        o.put("codec_set", codecSet ?: JSONObject.NULL)
        o.put("codec_set_ok", codecSetOk ?: JSONObject.NULL)
        _state.update {
            it.copy(
                band = o.optString("band").ifEmpty { null },
                subtitles = if (o.has("subtitles")) o.optBoolean("subtitles") else null,
                applied = o,
            )
        }
        return o
    }

    /**
     * Sends the last camera_config_applied again (with `resent: true`). The preset is applied
     * when the aircraft connects, usually before live streaming is on, when no message
     * reaches the PC. Called when live streaming starts.
     */
    fun resendApplied() {
        val (config, steps, reason) = lastApplied ?: return
        sendConfig("camera_config_applied", config, steps, reason, resent = true)
    }

    private fun sendConfig(event: String, config: JSONObject, steps: List<StepResult>?, reason: String, resent: Boolean = false) {
        val s = _state.value
        MessageBus.event(event) { o ->
            o.put("reason", reason)
            o.put("preset", s.presetName.name)
            o.put("config", config)
            if (steps != null) o.put("steps", JSONArray(steps.map { it.toJson() }))
            if (resent) o.put("resent", true)
        }
    }

    /** Waits until the camera answers a read (KeyCameraMode), at most [CAMERA_READY_TIMEOUT_MS]. */
    private suspend fun waitCameraReady() {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < CAMERA_READY_TIMEOUT_MS) {
            if (runCatching { get(CameraKey.KeyCameraMode) }.isSuccess) {
                Log.i(TAG, "camera: ready after ${System.currentTimeMillis() - t0} ms")
                return
            }
            delay(RETRY_DELAY_MS)
        }
        Log.w(TAG, "camera: not answering after $CAMERA_READY_TIMEOUT_MS ms; applying anyway")
    }

    /**
     * Ranges for the preset editor (ISO, shutter, focus position), read when the aircraft
     * connects and after every apply. A read can fail right after a connection; the
     * editor then offers nothing rather than values the aircraft may refuse.
     */
    private suspend fun readRanges() {
        runCatching { get(CameraKey.KeyISORange) }
            .onSuccess { r -> _state.update { it.copy(isoRange = r) }; Log.i(TAG, "camera: ISO range ${rangeText(r)}") }
            .onFailure { Log.w(TAG, "camera: ISO range not read: ${it.message}") }
        runCatching { get(CameraKey.KeyShutterSpeedRange) }
            .onSuccess { r -> _state.update { it.copy(shutterRange = r) }; Log.i(TAG, "camera: shutter range ${rangeText(r)}") }
            .onFailure { Log.w(TAG, "camera: shutter range not read: ${it.message}") }
        runCatching { get(CameraKey.KeyCameraFocusRingMinValue) }.onSuccess { v -> _state.update { it.copy(focusRingMin = v) } }
        runCatching { get(CameraKey.KeyCameraFocusRingMaxValue) }.onSuccess { v -> _state.update { it.copy(focusRingMax = v) } }
        Log.i(TAG, "camera: focus position limits ${_state.value.focusRingMin} … ${_state.value.focusRingMax}")
    }

    // ------------------------------------------------------------------ listened keys

    private fun listenKeys() {
        KeyManager.getInstance().cancelListen(this)
        listen(CameraKey.KeyCameraMode) { mode -> onCameraMode(mode) }
        listen(CameraKey.KeyIsRecording) { rec -> onRecording(rec == true) }
        listen(CameraKey.KeyRecordingTime) { t -> _state.update { it.copy(recordingTimeS = t ?: 0) } }
        listen(CameraKey.KeyNewlyGeneratedMediaFile) { f ->
            if (f != null) MessageBus.event("media_file") { o -> o.put("file", TelemetryCollector.toJsonValue(f)) }
        }
        listen(CameraKey.KeyCameraStorageInfos) { s -> _state.update { it.copy(storage = storageText(s)) } }
        listen(CameraKey.KeyCameraFocusMode) { m -> _state.update { it.copy(focusModeNow = m?.name) } }
        listen(CameraKey.KeyCameraFocusRingValue) { v -> _state.update { it.copy(focusRingNow = v) } }
    }

    private fun onCameraMode(mode: CameraMode?) {
        val previous = _state.value.cameraMode
        _state.update { it.copy(cameraMode = mode?.name) }
        if (mode == null || previous == null || previous == mode.name) return
        val lock = _state.value.modeLock
        val restore = lock && mode != CameraMode.VIDEO_NORMAL && applyJob?.isActive != true
        Log.w(TAG, "camera: mode changed $previous -> ${mode.name} (lock ${if (lock) "on" else "off"})")
        MessageBus.event("camera_mode_changed") { o ->
            o.put("from", previous)
            o.put("to", mode.name)
            o.put("lock", lock)
            o.put("action", if (restore) "restore" else "none")
        }
        if (restore) enforceMode()
    }

    /** With the lock on, sets VIDEO_NORMAL if the camera is in another mode. */
    private fun enforceMode() {
        val s = _state.value
        if (!s.modeLock || !s.connected || s.cameraMode == null || s.cameraMode == CameraMode.VIDEO_NORMAL.name) return
        scope.launch {
            runCatching { set(CameraKey.KeyCameraMode, CameraMode.VIDEO_NORMAL) }
                .onSuccess { Log.i(TAG, "camera: mode set back to VIDEO_NORMAL") }
                .onFailure { e ->
                    Log.w(TAG, "camera: could not set VIDEO_NORMAL back: ${e.message}")
                    MessageBus.event("error") { o -> o.put("where", "camera_mode_lock"); o.put("error", e.message) }
                }
        }
    }

    // ------------------------------------------------------------------ recording (microSD)

    fun startRecording() {
        if (!_state.value.connected || _state.value.recording) return
        Log.i(TAG, "camera: microSD recording start requested")
        MessageBus.event("record_start_requested")
        _state.update { it.copy(recordError = null) }
        scope.launch {
            runCatching { action(CameraKey.KeyStartRecord) }.onFailure { e ->
                Log.w(TAG, "camera: KeyStartRecord failed: ${e.message}")
                _state.update { it.copy(recordError = "start: ${e.message}") }
                MessageBus.event("error") { o -> o.put("where", "record_start"); o.put("error", e.message) }
            }
        }
    }

    fun stopRecording() {
        if (!_state.value.recording) return
        Log.i(TAG, "camera: microSD recording stop requested")
        stopRequested = true
        scope.launch {
            runCatching { action(CameraKey.KeyStopRecord) }.onFailure { e ->
                stopRequested = false
                Log.w(TAG, "camera: KeyStopRecord failed: ${e.message}")
                _state.update { it.copy(recordError = "stop: ${e.message}") }
                MessageBus.event("error") { o -> o.put("where", "record_stop"); o.put("error", e.message) }
            }
        }
    }

    private fun onRecording(rec: Boolean) {
        val was = _state.value.recording
        _state.update { it.copy(recording = rec) }
        if (rec == was) return
        if (rec) {
            Log.i(TAG, "camera: KeyIsRecording = true")
            MessageBus.event("record_started")
        } else {
            // requested = false: the aircraft stopped on its own (overheating, card full...).
            val requested = stopRequested
            stopRequested = false
            Log.i(TAG, "camera: KeyIsRecording = false (${if (requested) "requested" else "stopped by the aircraft"})")
            MessageBus.event("record_stopped") { o -> o.put("requested", requested) }
            if (!requested) _state.update { it.copy(recordError = "stopped by the aircraft") }
        }
    }

    // ------------------------------------------------------------------ gimbal

    /** Gimbal pitch to -90° (nadir), absolute; roll and yaw untouched (spec 7.9). */
    fun gimbalNadir() {
        if (!_state.value.connected) return
        scope.launch {
            // Only the documented fields are set (duration in s); timeout is left at its default.
            val rotation = GimbalAngleRotation().apply {
                setMode(GimbalAngleRotationMode.ABSOLUTE_ANGLE)
                setPitch(-90.0)
                setPitchIgnored(false)
                setRollIgnored(true)
                setYawIgnored(true)
                setDuration(1.0)
            }
            val r = runCatching { action(GimbalKey.KeyRotateByAngle, rotation) }
            val text = r.fold({ "OK" }, { "failed: ${it.message}" })
            Log.i(TAG, "camera: gimbal nadir $text")
            _state.update { it.copy(gimbal = text) }
            MessageBus.event("gimbal_nadir") { o ->
                o.put("ok", r.isSuccess)
                r.exceptionOrNull()?.let { o.put("error", it.message) }
            }
        }
    }

    // ------------------------------------------------------------------ MSDK helpers

    class DjiCallException(error: IDJIError) :
        Exception("${error.errorCode()}${error.description()?.let { " $it" } ?: ""}") {
        val code: String? = error.errorCode()
    }

    /** errorCode() of a key the aircraft does not handle. */
    private const val UNSUPPORTED = "REQUEST_HANDLER_NOT_FOUND"

    // Generic so that only getValue(DJIKey<T>, CompletionCallbackWithParam<T>) applies.
    private suspend fun <T> get(info: DJIKeyInfo<T>): T = withTimeout(STEP_TIMEOUT_MS) {
        suspendCancellableCoroutine { c ->
            KeyManager.getInstance().getValue(KeyTools.createKey(info), object : CommonCallbacks.CompletionCallbackWithParam<T> {
                override fun onSuccess(value: T) = c.resume(value)
                override fun onFailure(error: IDJIError) = c.resumeWithException(DjiCallException(error))
            })
        }
    }

    private suspend fun <T> set(info: DJIKeyInfo<T>, value: T): Unit = withTimeout(STEP_TIMEOUT_MS) {
        suspendCancellableCoroutine { c ->
            KeyManager.getInstance().setValue(KeyTools.createKey(info), value, object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() = c.resume(Unit)
                override fun onFailure(error: IDJIError) = c.resumeWithException(DjiCallException(error))
            })
        }
    }

    private suspend fun <R> action(info: DJIActionKeyInfo<*, R>): R = withTimeout(STEP_TIMEOUT_MS) {
        suspendCancellableCoroutine { c ->
            KeyManager.getInstance().performAction(KeyTools.createKey(info), object : CommonCallbacks.CompletionCallbackWithParam<R> {
                override fun onSuccess(value: R) = c.resume(value)
                override fun onFailure(error: IDJIError) = c.resumeWithException(DjiCallException(error))
            })
        }
    }

    private suspend fun <P, R> action(info: DJIActionKeyInfo<P, R>, param: P): R = withTimeout(STEP_TIMEOUT_MS) {
        suspendCancellableCoroutine { c ->
            KeyManager.getInstance().performAction(KeyTools.createKey(info), param, object : CommonCallbacks.CompletionCallbackWithParam<R> {
                override fun onSuccess(value: R) = c.resume(value)
                override fun onFailure(error: IDJIError) = c.resumeWithException(DjiCallException(error))
            })
        }
    }

    /**
     * Sets [value]; if the set fails, reads the key back and accepts it when it already
     * holds [value]. The aircraft can refuse a set (REQUEST_HANDLER_NOT_FOUND seen for
     * KeyCameraMode in F5) when the value is already active. Returns the value's text,
     * with " (already set)" in that case.
     */
    private suspend fun <T> ensure(info: DJIKeyInfo<T>, value: T): String {
        val text = (value as? Enum<*>)?.name ?: value.toString()
        val setError = runCatching { set(info, value) }.exceptionOrNull() ?: return text
        val now = runCatching { get(info) }.getOrNull()
        if (now == value) return "$text (already set)"
        throw setError
    }

    /**
     * Polls KeyFrequencyBand until it has reported [band] for [BAND_STABLE_MS] without a
     * break; fails after [BAND_SETTLE_MS].
     */
    private suspend fun waitBand(band: FrequencyBand) {
        val deadline = SystemClock.elapsedRealtime() + BAND_SETTLE_MS
        var now: FrequencyBand? = null
        var stableSince: Long? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            now = runCatching { get(AirLinkKey.KeyFrequencyBand) }.getOrNull()
            val t = SystemClock.elapsedRealtime()
            if (now == band) {
                if (stableSince == null) stableSince = t
                if (t - stableSince >= BAND_STABLE_MS) return
            } else {
                stableSince = null
            }
            delay(BAND_POLL_MS)
        }
        throw IllegalStateException(
            "band set, but not stable after ${BAND_SETTLE_MS / 1000} s (last reported ${now?.name ?: "unknown"})"
        )
    }

    /** "ISO_100 … ISO_6400 (12 values)", for logs and step errors. */
    private fun rangeText(range: List<Enum<*>>?): String = when {
        range == null -> "range not read"
        range.isEmpty() -> "empty range"
        else -> "${range.first().name} … ${range.last().name} (${range.size} values)"
    }

    private fun <T> listen(info: DJIKeyInfo<T>, onValue: (T?) -> Unit) {
        KeyManager.getInstance().listen(KeyTools.createKey(info), this, true) { _, newValue -> onValue(newValue) }
    }

    private fun storageText(s: CameraStorageInfos?): String? =
        s?.cameraStorageInfoList?.joinToString("; ") { i ->
            "${i.storageType?.name ?: "?"} ${i.storageState?.name ?: "?"} ${i.storageLeftCapacity ?: "?"}/${i.storageCapacity ?: "?"} MB"
        }
}

data class StepResult(
    val step: Int,
    val title: String,
    val value: String?,
    val ok: Boolean,
    val error: String? = null,
    /** The aircraft does not handle the key (REQUEST_HANDLER_NOT_FOUND after the retry). */
    val unsupported: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("step", step).put("title", title).put("ok", ok).put("unsupported", unsupported)
        .put("value", value ?: JSONObject.NULL).put("error", error ?: JSONObject.NULL)
}

/** Drone camera state for the UI. */
data class CameraState(
    val connected: Boolean = false,
    val presetName: PresetName = PresetName.OUTDOOR,
    val preset: CameraPreset = PresetName.OUTDOOR.default,
    val modeLock: Boolean = true,
    val applying: Boolean = false,
    /** Step being applied, e.g. "4. resolution and frame rate". */
    val step: String? = null,
    /** Summary of the last apply, e.g. "OK (Outdoor)". */
    val lastApply: String? = null,
    val lastSteps: List<StepResult> = emptyList(),
    /** Last read-back (camera_config_applied / _snapshot). */
    val applied: JSONObject? = null,
    val band: String? = null,
    val subtitles: Boolean? = null,
    val cameraMode: String? = null,
    val recording: Boolean = false,
    val recordingTimeS: Int = 0,
    val recordError: String? = null,
    val storage: String? = null,
    val gimbal: String? = null,
    val isoRange: List<dji.sdk.keyvalue.value.camera.CameraISO> = emptyList(),
    val shutterRange: List<dji.sdk.keyvalue.value.camera.CameraShutterSpeed> = emptyList(),
    /** Focus as the aircraft reports it, and the limits of the manual position. */
    val focusModeNow: String? = null,
    val focusRingNow: Int? = null,
    val focusRingMin: Int? = null,
    val focusRingMax: Int? = null,
    val focusError: String? = null,
)
