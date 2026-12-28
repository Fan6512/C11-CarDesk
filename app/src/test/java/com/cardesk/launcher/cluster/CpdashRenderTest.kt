package com.cardesk.launcher.cluster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CpdashRenderTest {
    @Test fun clearModesKeepCenterTransparent() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val view = ClearDashboard.Face(context, false)
        for (w in listOf(1024, 1600)) {
            val h = 384
            val buffer = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            view.layout(0,0,w,h)
            val lane = (w*.14f).toInt()
            val row = IntArray(w)
            var previous = 0
            for (full in listOf(false,true)) {
                view.detailed = full
                buffer.eraseColor(0)
                view.draw(Canvas(buffer))
                var left = 0
                var right = 0
                for (y in 0 until h) {
                    buffer.getPixels(row,0,w,0,y,w,1)
                    for (x in 0 until w) if (row[x] != 0) when {
                        x < lane -> left++
                        x >= w-lane -> right++
                        else -> fail("Opaque center at $x,$y")
                    }
                }
                assertTrue(left > 0 && right > 0)
                assertTrue(left + right > previous)
                previous = left + right
            }
        }
    }

    @Test fun shippedExamples() {
        val map = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        map.eraseColor(Color.DKGRAY)
        val frame = Bitmap.createBitmap(2048, 768, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(frame.width * frame.height)
        val data = mutableMapOf<String, Any>(
            "vehicle.speedKmh" to 86, "vehicle.speedText" to "86", "vehicle.speedText1" to "86.0",
            "vehicle.socValue" to 72, "vehicle.socText" to "72", "vehicle.gearText" to "D",
            "vehicle.powerValue" to 42, "vehicle.powerAbsText" to "42.0", "vehicle.powerAbsInt" to "42",
            "vehicle.isReady" to true, "vehicle.hasPower" to true, "vehicle.hasEvRange" to true,
            "vehicle.evRangeText" to "312", "vehicle.hasTireAnyPos" to true, "vehicle.hasTirePressure" to true,
            "vehicle.leftTurnOn" to true, "vehicle.rightTurnOn" to true, "vehicle.lowBeamOn" to true,
            "vehicle.cruiseMode" to "ACC", "vehicle.cruiseSetSpeedKmh" to 90, "vehicle.cruiseActive" to true,
            "vehicle.faultNames" to listOf("TEST"), "vehicle.tireFlBarText" to "2.4",
            "media.hasTrack" to true, "media.title" to "Test", "media.progress" to .4,
            "sys.timeHHmm" to "10:18", "sys.dateYmd" to "2026-12-28",
            "navi.hasLanes" to true, "navi.lanes" to listOf("↑","→"), "navi.nextRoadName" to "A",
            "navi.remainDistance" to "300 m", "param.tireMode" to "rotate", "param.rightCutout" to "waveform"
        )
        val unique = mutableSetOf<Int>()
        for (id in listOf(1, 2, 3, 6)) {
            val name = "builtin_style_$id"
            val theme = Cpdash(File("../reference/cpdash-themes/$name.cpdash.json").readText())
            fun draw(t: Long, dark: Boolean, phase: String = "", elapsed: Long = 0): Int {
                frame.eraseColor(0)
                theme.render(Canvas(frame), data, dark, t, phase, elapsed, map)
                frame.getPixels(pixels,0,frame.width,0,0,frame.width,frame.height)
                return pixels.contentHashCode()
            }
            data["navi.hasLanes"] = false
            data["sys.showMap"] = false
            data["navi.showCard"] = false
            data["vehicle.isPluggedIn"] = false
            data["vehicle.powerValue"] = 42
            data["param.rightCutout"] = "waveform"
            val dark = draw(0,true)
            assertTrue(name, pixels.count { it != 0 } > 10000)
            assertTrue(name, unique.add(dark))
            System.getProperty("dash.out")?.let { dir ->
                File(dir,"$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
            data["vehicle.speedText"] = "112"
            data["vehicle.speedText1"] = "112.0"
            assertNotEquals(name, dark, draw(0,true))
            data["vehicle.speedText"] = "86"
            data["vehicle.speedText1"] = "86.0"
            assertNotEquals(name, dark, draw(0,false))
            assertNotEquals(name, dark, draw(0,true,"enter",120))
            assertNotEquals(name, dark, draw(0,true,"exit",320))
            data["vehicle.powerValue"] = -28
            draw(240,true)
            assertNotEquals(name, dark, draw(660,true))
            data["navi.hasLanes"] = true
            data["sys.showMap"] = true
            data["navi.showCard"] = true
            assertNotEquals(name, dark, draw(1200,false))
            data["vehicle.isPluggedIn"] = true
            data["param.rightCutout"] = "lyric"
            draw(2000,true)
            data["param.tireMode"] = "all"
            data["param.speedDecimals"] = "1"
            data["param.powerDecimals"] = "1"
            data["param.centerMode"] = "vehicle"
            draw(3200,false)
            listOf("param.tireMode","param.speedDecimals","param.powerDecimals","param.centerMode").forEach { data.remove(it) }
            data["param.tireMode"] = "rotate"
        }
    }
}
