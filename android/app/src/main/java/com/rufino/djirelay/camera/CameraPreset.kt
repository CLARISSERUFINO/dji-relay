package com.rufino.djirelay.camera

import android.content.Context
import dji.sdk.keyvalue.value.camera.CameraAntiFlicker
import dji.sdk.keyvalue.value.camera.CameraColor
import dji.sdk.keyvalue.value.camera.CameraFocusMode
import dji.sdk.keyvalue.value.camera.CameraISO
import dji.sdk.keyvalue.value.camera.CameraShutterSpeed

/**
 * Camera preset applied by [DroneCamera] (spec 7.9 steps 6-11). Two presets, edited and
 * persisted in the app: manual exposure and a fixed white balance keep the image, and so
 * SSL-Vision's colour calibration, stable during a capture.
 */
data class CameraPreset(
    val iso: CameraISO,
    val shutter: CameraShutterSpeed,
    /** Manual white balance in kelvin; sent as kelvin / 100 (DJI: value * 100 = K). */
    val wbKelvin: Int,
    val color: CameraColor = CameraColor.NONE,
    /** AF (default) or MANUAL; with MANUAL the lens is held at [focusRing]. */
    val focus: CameraFocusMode = CameraFocusMode.AF,
    /** Manual focus position (KeyCameraFocusRingValue, no documented unit); null = none locked yet. */
    val focusRing: Int? = null,
    val antiFlicker: CameraAntiFlicker,
) {
    companion object {
        const val WB_MIN_K = 2000
        const val WB_MAX_K = 10000
        const val WB_STEP_K = 100
    }
}

enum class PresetName(val label: String, val default: CameraPreset) {
    // Full sun (open field): f/1.7 is fixed and there is no ND filter, so ISO 100 at the
    // fastest shutter of the Mini 3 Pro (1/8000) is still about half a stop bright.
    OUTDOOR(
        "Sun",
        CameraPreset(
            iso = CameraISO.ISO_100,
            shutter = CameraShutterSpeed.SHUTTER_SPEED1_8000,
            wbKelvin = 5500,
            antiFlicker = CameraAntiFlicker.ANTI_FLICKER_OFF,
        ),
    ),
    // Shade (under trees) or overcast sky: about 4 stops less light than full sun.
    SHADE(
        "Shade",
        CameraPreset(
            iso = CameraISO.ISO_100,
            shutter = CameraShutterSpeed.SHUTTER_SPEED1_1000,
            wbKelvin = 6500,
            antiFlicker = CameraAntiFlicker.ANTI_FLICKER_OFF,
        ),
    ),
    INDOOR(
        "Indoor",
        CameraPreset(
            iso = CameraISO.ISO_400,
            shutter = CameraShutterSpeed.SHUTTER_SPEED1_120,
            wbKelvin = 4000,
            // Mains in Brazil: 60 Hz.
            antiFlicker = CameraAntiFlicker.ANTI_FLICKER_60HZ,
        ),
    ),
}

/** Persists the selected preset, the edits of each preset and the camera mode lock. */
class CameraPresetStore(context: Context) {
    private val prefs = context.getSharedPreferences("camera_preset", Context.MODE_PRIVATE)

    var selected: PresetName
        get() = enumOr(prefs.getString("selected", null), PresetName.OUTDOOR)
        set(value) = prefs.edit().putString("selected", value.name).apply()

    var modeLock: Boolean
        get() = prefs.getBoolean("mode_lock", true)
        set(value) = prefs.edit().putBoolean("mode_lock", value).apply()

    fun load(name: PresetName): CameraPreset {
        val d = name.default
        val p = "${name.name}."
        return CameraPreset(
            iso = enumOr(prefs.getString(p + "iso", null), d.iso),
            shutter = enumOr(prefs.getString(p + "shutter", null), d.shutter),
            wbKelvin = prefs.getInt(p + "wb_kelvin", d.wbKelvin),
            color = enumOr(prefs.getString(p + "color", null), d.color),
            focus = enumOr(prefs.getString(p + "focus", null), d.focus),
            focusRing = prefs.getInt(p + "focus_ring", -1).takeIf { it >= 0 },
            antiFlicker = enumOr(prefs.getString(p + "anti_flicker", null), d.antiFlicker),
        )
    }

    fun save(name: PresetName, preset: CameraPreset) {
        val p = "${name.name}."
        prefs.edit()
            .putString(p + "iso", preset.iso.name)
            .putString(p + "shutter", preset.shutter.name)
            .putInt(p + "wb_kelvin", preset.wbKelvin)
            .putString(p + "color", preset.color.name)
            .putString(p + "focus", preset.focus.name)
            .putInt(p + "focus_ring", preset.focusRing ?: -1)
            .putString(p + "anti_flicker", preset.antiFlicker.name)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
