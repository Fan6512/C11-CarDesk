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
        val simple = ClearDashboard.signals(false, now)
        assertEquals(mapOf("param.detailed" to false, "vehicle.speedText" to "38", "vehicle.socText" to "0"), simple)
        val full = ClearDashboard.signals(true, now)
        assertEquals("D", full["vehicle.gearText"])
        assertEquals("102", full["vehicle.evRangeText"])
        assertEquals("--", full["vehicle.avgConsumptionText"])
        assertEquals("未充电", full["vehicle.chargeStatusText"])
        assertEquals(6, ClearDashboard.signals(true, now + 61_000).values.count { it == "--" })
    }
}
