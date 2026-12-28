package com.cardesk.launcher.cluster

import com.cardesk.launcher.vehicle.signal.SignalKey
import com.cardesk.launcher.vehicle.signal.SignalOrigin
import com.cardesk.launcher.vehicle.signal.VehicleSignalHub
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ClearDashboardTest {
    private val hub = VehicleSignalHub.engine

    @After fun reset() = hub.resetAll()

    @Test fun liveFieldsAndExpiry() {
        val now = 100_000L
        hub.offer(SignalKey.SPEED_KMH, 38f, SignalOrigin.LOCAL_LOG, now)
        hub.offer(SignalKey.SOC_PERCENT, 0, SignalOrigin.LOCAL_LOG, now)
        hub.offer(SignalKey.GEAR, "D", SignalOrigin.LOCAL_LOG, now)
        hub.offer(SignalKey.RANGE_EV_KM, 102, SignalOrigin.LOCAL_LOG, now)
        hub.offer(SignalKey.CHARGING, false, SignalOrigin.LOCAL_LOG, now)
        fun values(detailed: Boolean, at: Long) = buildList<String> {
            ClearDashboard.fields(detailed, at) { right, _, value, _, _ ->
                add(if (right) "R$value" else "L$value")
            }
        }
        assertEquals(listOf("L38", "R0"), values(false, now))
        assertEquals(listOf("L38", "R0", "LD", "R102", "L--", "R未充电"), values(true, now))
        assertEquals(listOf("L--", "R--", "L--", "R--", "L--", "R--"), values(true, now + 61_000))
    }
}
