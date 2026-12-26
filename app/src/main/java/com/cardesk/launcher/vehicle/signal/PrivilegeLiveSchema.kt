package com.cardesk.launcher.vehicle.signal

/**
 * The unversioned /api/state?source=live "live-snapshot" envelope implemented by
 * C11CarTool (576dabc6, PrivilegeWebServer). Its gear is an uncalibrated 1110 enum
 * and its speed decoder may produce zero for malformed input. Never use this
 * adapter for safe-driving decisions, or turn switch state as a lamp edge.
 */
internal object PrivilegeLiveSchema {
    data class Snapshot(val at: Long, val display: Map<SignalKey, SignalValue<Any>>)

    fun parse(body: Map<String, Any?>?, receivedAt: Long): Snapshot? {
        if (body == null || body["success"] != true || body["daemonActive"] != true ||
            body["source"] != "live-snapshot" || body.containsKey("schemaVersion")) return null
        val at = integer(body["ts"])?.takeIf { it in 1L..receivedAt } ?: return null
        val telemetry = body["telemetry"] as? Map<*, *> ?: return null
        val signals = body["signals"] as? Map<*, *> ?: return null
        val ages = body["fieldAgeMs"] as? Map<*, *> ?: return null

        val display = mutableMapOf<SignalKey, SignalValue<Any>>()
        fun add(key: SignalKey, value: Any?, ageKey: String) {
            if (value == null || !SignalFusionEngine.isValid(key, value)) return
            val age = integer(ages[ageKey])?.takeIf { it in 0L..key.staleMs && it < at } ?: return
            // Producer computes the age after setting ts; subtracting from ts is conservative.
            // Use the producer's snapshot time, not the HTTP receipt/poll time.
            val observed = at - age
            if (receivedAt - observed > key.staleMs) return
            display[key] = SignalValue(value, SignalOrigin.PRIVILEGE_LIVE, observed)
        }

        // Actual producer returns raw numeric strings for 1110. Do not map them.
        // gearMs is max(age-source timestamps); only explicit matching semantic values
        // in BOTH snapshots can be a display candidate, never a confirmed gear state.
        val g = telemetry["gear"] as? String
        if (g != null && g in setOf("P", "R", "N", "D") && g == signals["signal.gear"]) {
            add(SignalKey.GEAR, g, "gearMs")
        }

        // Physical positive km/h with its own age. Zero may be malformed data at source;
        // also don't truncate a sub-1 km/h candidate to a deceptive zero in the integer UI.
        val speed = (telemetry["speed"] as? Number)?.toDouble()?.takeIf { it in 1.0..260.0 }
        add(SignalKey.SPEED_KMH, speed?.toFloat(), "speedMs")

        // No per-field age or calibrated units are supplied for SOC/SOE/range/fuel
        // in this protocol. They are deliberately not promoted from raw telemetry.
        return Snapshot(at, display.toMap())
    }

    private fun integer(value: Any?): Long? = (value as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it in 0.0..9_000_000_000_000_000.0 && it % 1.0 == 0.0 }
        ?.toLong()
}
