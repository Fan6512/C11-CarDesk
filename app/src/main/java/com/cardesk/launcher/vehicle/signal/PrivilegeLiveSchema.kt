package com.cardesk.launcher.vehicle.signal

/**
 * The unversioned /api/state?source=live "live-snapshot" envelope implemented by
 * C11CarTool (576dabc6, PrivilegeWebServer). Its gear is an uncalibrated 1110 enum
 * and its speed decoder may produce zero for malformed input. Never use this
 * adapter for safe-driving decisions, or turn switch state as a lamp edge.
 */
internal object PrivilegeLiveSchema {
    // One 3 s sampling interval plus one UI refresh. Never expose these hints to control paths.
    private const val HINT_TTL_MS = 4_000L

    data class Snapshot(
        val at: Long,
        val display: Map<SignalKey, SignalValue<Any>>,
        private val turn: SignalValue<String>?,
        private val steering: SignalValue<Double>?,
    ) {
        fun steeringSummary(now: Long): String? {
            if (now < at) return null
            val switch = turn?.takeIf { it.ageMs(now) <= HINT_TTL_MS }?.value
            val angle = steering?.takeIf { it.ageMs(now) <= HINT_TTL_MS }?.value
            if (switch == null && angle == null) return null
            val degrees = angle?.let { String.format(java.util.Locale.ROOT, "%.2f°", it) } ?: "--"
            return "${switch ?: "--"} · 转角 $degrees"
        }
    }

    fun parse(body: Map<String, Any?>?, receivedAt: Long): Snapshot? {
        if (body == null || body["success"] != true || body["daemonActive"] != true ||
            body["source"] != "live-snapshot" || body.containsKey("schemaVersion")) return null
        val at = integer(body["ts"])?.takeIf { it in 1L..receivedAt } ?: return null
        val telemetry = body["telemetry"] as? Map<*, *> ?: return null
        val signals = body["signals"] as? Map<*, *> ?: return null
        val ages = body["fieldAgeMs"] as? Map<*, *> ?: return null

        // Anchor freshness to the producer snapshot, never to the time the HTTP reply arrived.
        fun <T : Any> sample(value: T?, ageKey: String, ttl: Long): SignalValue<T>? {
            if (value == null) return null
            val age = integer(ages[ageKey])?.takeIf { it <= ttl && it < at } ?: return null
            val observed = at - age
            if (receivedAt - observed > ttl) return null
            return SignalValue(value, SignalOrigin.PRIVILEGE_LIVE, observed)
        }

        val display = mutableMapOf<SignalKey, SignalValue<Any>>()
        fun add(key: SignalKey, value: Any?, ageKey: String) {
            if (value == null || !SignalFusionEngine.isValid(key, value)) return
            sample(value, ageKey, key.staleMs)?.let { display[key] = it }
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
        val turn = when (signals["signal.turn"]) {
            "left" -> "左转"
            "right" -> "右转"
            "hazard" -> "双闪"
            "off" -> "转向关"
            else -> null
        }
        // The producer also returns zero for short or non-finite EPS payloads.
        val angle = (telemetry["steeringAngle"] as? Number)?.toDouble()
            ?.takeIf { kotlin.math.abs(it) in 0.01..1080.0 }
        return Snapshot(at, display.toMap(),
            sample(turn, "turnMs", HINT_TTL_MS), sample(angle, "steeringMs", HINT_TTL_MS))
    }

    private fun integer(value: Any?): Long? = (value as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it in 0.0..9_000_000_000_000_000.0 && it % 1.0 == 0.0 }
        ?.toLong()
}
