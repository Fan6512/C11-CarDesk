package com.cardesk.launcher.vehicle.signal

import org.junit.Assert.*
import org.junit.Test

class PrivilegeSteeringTest {
    private val now = 100_000L

    private fun sample(turn: Any? = "left", angle: Any? = -12.25, turnAge: Any? = 300,
                       angleAge: Any? = 500, delay: Long = 0): PrivilegeLiveSchema.Snapshot =
        PrivilegeLiveSchema.parse(mapOf(
            "success" to true, "source" to "live-snapshot", "ts" to now, "daemonActive" to true,
            "signals" to mapOf("signal.turn" to turn), "telemetry" to mapOf("steeringAngle" to angle),
            "fieldAgeMs" to mapOf("turnMs" to turnAge, "steeringMs" to angleAge)
        ), now + delay)!!

    @Test fun switchAndAngleAreSeparateFromVehicleControl() {
        val snapshot = sample()
        assertTrue(snapshot.display.isEmpty())
        assertEquals("左转 · 转角 -12.25°", snapshot.steeringSummary(now))
        assertEquals("右转 · 转角 10.50°", sample("right", 10.5).steeringSummary(now))
        assertEquals("双闪 · 转角 --", sample("hazard", 0).steeringSummary(now))
        assertEquals("转向关 · 转角 --", sample("off", null).steeringSummary(now))
    }

    @Test fun ageIncludesTransportAndTimeSinceLastRefresh() {
        val snapshot = sample(delay = 200)
        assertNull(snapshot.steeringSummary(now - 1))
        assertEquals("左转 · 转角 --", snapshot.steeringSummary(now + 3501))
        assertNull(snapshot.steeringSummary(now + 3701))
        assertNull(sample(delay = 3701).steeringSummary(now + 3701))
        assertEquals("-- · 转角 -12.25°", sample(turnAge = 4001).steeringSummary(now))
    }

    @Test fun rejectUnknownAndMalformedFieldsIndependently() {
        for (angle in listOf(null, "1", 0, Double.NaN, Double.POSITIVE_INFINITY, 2000, -2000)) {
            assertNull(sample("unknown", angle).steeringSummary(now))
        }
        for (age in listOf(null, -1, 1.1, "1", 4001)) {
            assertNull(sample(turnAge = age, angleAge = age).steeringSummary(now))
        }
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], manifest = org.robolectric.annotation.Config.NONE)
class PrivilegeVehiclePageTest {
    @Test fun baseReferenceDoesNotReplaceLocalLampAndClearsOnDisconnect() {
        val hub = VehicleSignalHub
        val now = System.currentTimeMillis()
        val body = org.json.JSONObject("""{
            "success":true, "daemonActive":true, "source":"live-snapshot", "ts":$now,
            "signals":{"signal.turn":"right"}, "telemetry":{"steeringAngle":-12.25},
            "fieldAgeMs":{"turnMs":50,"steeringMs":70}
        }""")
        val page = com.cardesk.launcher.ui.pages.VehiclePage(
            org.robolectric.RuntimeEnvironment.getApplication(), com.cardesk.launcher.core.Palettes.day)
        val local = com.cardesk.launcher.vehicle.VehicleInfo(turnLeft = true, turnRight = false)
        fun value(label: String): String {
            val views = arrayListOf<android.view.View>()
            page.findViewsWithText(views, label, android.view.View.FIND_VIEWS_WITH_TEXT)
            val row = views.single().parent as android.view.ViewGroup
            return (row.getChildAt(1) as android.widget.TextView).text.toString()
        }
        try {
            hub.acceptLive(body, now)
            page.bind(local)
            assertEquals("右转 · 转角 -12.25°", value("基座参考"))
            assertEquals("左闪", value("转向灯"))
            hub.acceptLive(null, now + 1)
            page.bind(local)
            assertEquals("--", value("基座参考"))
            assertEquals("左闪", value("转向灯"))
        } finally {
            hub.acceptLive(null, now + 2)
            hub.engine.resetAll()
        }
    }
}
