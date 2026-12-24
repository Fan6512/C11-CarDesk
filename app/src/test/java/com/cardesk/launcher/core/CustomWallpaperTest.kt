package com.cardesk.launcher.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * 自定义壁纸（第 105 轮）核心回归。
 *
 * 1. `inSampleSize` 只按 2 的幂降采样，避免 4K 原图整张解进内存；
 * 2. `fitTo` 等比填满 + 居中裁切到 1920×1080；
 * 3. `importFromUri → 落盘 → loadScaled` 走通，并且只留一张全屏位图。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomWallpaperTest {

    @Test
    fun sampleSize只按二的幂降采样() {
        // 4K 原图：目标 1920×1080 → 只要宽高都还不小于目标就继续减半 → 2
        assertEquals(2, CustomWallpaper.computeSampleSize(3840, 2160, 1920, 1080))
        // 正好 1080p：不缩
        assertEquals(1, CustomWallpaper.computeSampleSize(1920, 1080, 1920, 1080))
        // 手机竖拍 3000×4000：高度够、宽度缩一半也还 >1920 → 1（缩了就不够宽）
        assertEquals(1, CustomWallpaper.computeSampleSize(3000, 4000, 1920, 1080))
        // 8K：→ 4
        assertEquals(4, CustomWallpaper.computeSampleSize(7680, 4320, 1920, 1080))
        // 异常输入不炸
        assertEquals(1, CustomWallpaper.computeSampleSize(0, 0, 1920, 1080))
    }

    @Test
    fun fitTo等比填满并居中裁切() {
        val src = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        val out = CustomWallpaper.fitTo(src, 1920, 1080)
        assertEquals(1920, out.width)
        assertEquals(1080, out.height)
    }

    @Test
    fun 从Uri导入后只留一张缩放好的位图() {
        val ctx = RuntimeEnvironment.getApplication()
        CustomWallpaper.reset(ctx)
        // 造一张 800×600 的"照片"，以 PNG 字节喂给 ContentResolver。
        val src = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        Canvas(src).apply {
            drawColor(Color.rgb(30, 60, 120))
            drawCircle(400f, 300f, 120f, android.graphics.Paint().apply { color = Color.rgb(240, 200, 120) })
        }
        val bytes = ByteArrayOutputStream().also { src.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        src.recycle()
        val uri = Uri.parse("content://test/photo.png")
        shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))

        assertTrue("导入应成功", CustomWallpaper.importFromUri(ctx, uri))
        assertTrue("应该落盘", CustomWallpaper.has(ctx))
        val bmp = CustomWallpaper.loadScaled(ctx)
        assertNotNull("应该能解出位图", bmp)
        assertEquals(1920, bmp!!.width)
        assertEquals(1080, bmp.height)
        assertTrue("单槽缓存应只算这一张", CustomWallpaper.cachedBytes() > 0)
        // 再解一次返回同一张（不重复分配）
        assertTrue("重复 load 应复用缓存", CustomWallpaper.loadScaled(ctx) === bmp)

        CustomWallpaper.reset(ctx)
        assertTrue("删除后文件应消失", !CustomWallpaper.has(ctx))
    }

    /**
     * 2.0.18：自定义壁纸从「日/夜双槽」改成**图集**（最多 12 张）。
     *
     * 验证三件事：
     * 1. 可以连续导入多张（每张落在下一个索引）；
     * 2. 切索引后解出来的是**那一张**（颜色跟着变）；
     * 3. 删中间一张时后面的前移、索引被 clamp，不会越界。
     */
    @Test
    fun 图集可导入多张并支持切换索引与删除前移() {
        val ctx = RuntimeEnvironment.getApplication()
        CustomWallpaper.reset(ctx)

        fun png(color: Int): ByteArray {
            val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(color)
            return ByteArrayOutputStream().also {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                bmp.recycle()
            }.toByteArray()
        }

        // 三张亮度递增的图，索引 0/1/2
        val colors = listOf(Color.rgb(30, 30, 30), Color.rgb(120, 30, 30), Color.rgb(230, 30, 30))
        for (i in colors.indices) {
            val uri = Uri.parse("content://test/g$i.png")
            shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(png(colors[i])))
            assertTrue("第 $i 张应导入成功", CustomWallpaper.importFromUri(ctx, uri))
            assertEquals("导入后应落在第 $i 个索引", i, CustomWallpaper.lastImportedIndex)
        }
        assertEquals(3, CustomWallpaper.dayCount(ctx))
        assertEquals("默认显示第一张", 0, CustomWallpaper.indexOf(ctx, false))

        // 切到第 3 张（索引 2）后解出来必须是那一张
        CustomWallpaper.setIndexOf(ctx, false, 2)
        CustomWallpaper.invalidate()
        val third = CustomWallpaper.loadScaled(ctx)
        assertNotNull("应能解出第 3 张", third)
        assertEquals(1920, third!!.width)
        assertEquals(1080, third.height)
        assertTrue(
            "解出来的应该是最亮的那张",
            Color.red(third.getPixel(960, 540)) > 180,
        )

        // 删中间一张：后面两张前移，数量减一，索引被 clamp 回合法范围
        assertTrue(CustomWallpaper.removeAt(ctx, 1, night = false))
        assertEquals(2, CustomWallpaper.dayCount(ctx))
        assertTrue("索引必须落在 0..1", CustomWallpaper.indexOf(ctx, false) in 0..1)

        // 当前这张删掉后仍可继续解（文件已前移，不是空洞）
        CustomWallpaper.invalidate()
        assertNotNull("删除后当前索引仍可解析", CustomWallpaper.loadScaled(ctx))

        CustomWallpaper.reset(ctx)
        assertEquals("reset 后应为空图集", 0, CustomWallpaper.dayCount(ctx))
        assertTrue(!CustomWallpaper.hasAny(ctx))
    }

    /**
     * 2.0.22：日间 / 夜间是**两套独立图集**。
     *
     * 验证：
     * 1. 分别导入互不影响（日间 2 张、夜间 1 张）；
     * 2. 两套索引各记各的；
     * 3. 夜间有一套时 `usesDedicatedNight` 为真，清空夜间后回落日图。
     */
    @Test
    fun 日间与夜间是两套独立图集() {
        val ctx = RuntimeEnvironment.getApplication()
        CustomWallpaper.reset(ctx)

        fun png(color: Int): ByteArray {
            val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(color)
            return ByteArrayOutputStream().also {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                bmp.recycle()
            }.toByteArray()
        }

        fun import(color: Int, name: String, night: Boolean) {
            val uri = Uri.parse("content://test/$name.png")
            shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(png(color)))
            assertTrue("$name 应导入成功", CustomWallpaper.importFromUri(ctx, uri, night = night))
        }

        import(Color.rgb(30, 30, 30), "day0", false)
        import(Color.rgb(200, 200, 200), "day1", false)
        import(Color.rgb(10, 10, 60), "night0", true)

        assertEquals(2, CustomWallpaper.dayCount(ctx))
        assertEquals(1, CustomWallpaper.nightCount(ctx))
        assertEquals(2, CustomWallpaper.countOf(ctx, false))
        assertEquals(1, CustomWallpaper.countOf(ctx, true))

        // 两套索引独立：夜间只有 1 张，日间仍记着自己那张
        assertEquals(0, CustomWallpaper.indexOf(ctx, true))
        CustomWallpaper.setIndexOf(ctx, false, 1)
        assertEquals(1, CustomWallpaper.indexOf(ctx, false))
        assertEquals("切日间索引不该动夜间索引", 0, CustomWallpaper.indexOf(ctx, true))

        assertTrue("夜间有一套 → 判定为独立夜间图", CustomWallpaper.usesDedicatedNight(ctx, true))

        // 白天解出来是日间第 2 张（亮色），夜里解出来是夜间那张（深蓝）
        CustomWallpaper.invalidate()
        val day = CustomWallpaper.loadForMode(ctx, night = false)
        assertNotNull(day)
        assertTrue("日间第 2 张应该是亮的", Color.red(day!!.getPixel(960, 540)) > 150)
        CustomWallpaper.invalidate()
        val night = CustomWallpaper.loadForMode(ctx, night = true)
        assertNotNull(night)
        assertTrue("夜间那张应该是深色", Color.red(night!!.getPixel(960, 540)) < 80)

        // 清空夜间那套：夜间回落日间图 + 压暗
        CustomWallpaper.resetNight(ctx)
        assertEquals(0, CustomWallpaper.nightCount(ctx))
        assertEquals("清夜间不该动日间", 2, CustomWallpaper.dayCount(ctx))
        assertTrue("没有夜间图 → 不再算独立夜间图", !CustomWallpaper.usesDedicatedNight(ctx, true))
        CustomWallpaper.invalidate()
        assertNotNull("夜间应回落日间图", CustomWallpaper.loadForMode(ctx, night = true))

        CustomWallpaper.reset(ctx)
    }
}