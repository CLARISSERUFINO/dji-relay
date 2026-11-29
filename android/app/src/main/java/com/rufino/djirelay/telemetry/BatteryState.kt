package com.rufino.djirelay.telemetry

/**
 * Drone battery for the UI (spec 7.11), from the telemetry keys: null until a value has
 * been received; cleared when the aircraft disconnects.
 */
data class BatteryState(
    /** BatteryKey.KeyChargeRemainingInPercent. */
    val percent: Int? = null,
    /** BatteryKey.KeyVoltage, mV (pack voltage). */
    val voltageMv: Int? = null,
    /** FlightControllerKey.KeyLowBatteryRTHInfo -> remainingFlightTime, s (DJI: time left
     * before the aircraft must return home with the battery reserve, landing included). */
    val remainingFlightS: Int? = null,
    /** FlightControllerKey.KeyIsLowBatteryWarning. */
    val low: Boolean = false,
    /** FlightControllerKey.KeyIsSeriousLowBatteryWarning. */
    val seriousLow: Boolean = false,
) {
    /** For example "37 %  7.15 V  ~12 min", or "-" before any value. */
    fun text(): String {
        val parts = buildList {
            percent?.let { add("$it %") }
            voltageMv?.let { add("%.2f V".format(it / 1000.0)) }
            remainingFlightS?.let { if (it > 0) add("~${(it + 30) / 60} min") }
        }
        return if (parts.isEmpty()) "-" else parts.joinToString("  ")
    }
}
