package com.cardesk.launcher.blind

import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

/**
 * 侧视鱼眼去畸变的**纯投影数学**（无 Android/GL 依赖，可 JVM 单测）。
 *
 * 模型常数来自对《乐盯补盲助手》`SideProjection` / `SideMesh` 着色器的解析（`docs/06` §4）：
 * 源画面 960×768 单路鱼眼，主点 `(480, 384)`，焦距 `276.060726575157 px`，
 * 径向三次项 `-0.026521051631816894`（`theta + k·theta³`），水平视场 110°，
 * 采样点裁剪在 `[1, 958] × [1, 766]`。
 *
 * 渲染时（M3 里程碑）会把这里的同一套公式写进 GLSL 片元着色器；本类负责：
 * 1. 让公式与常数可被 JVM 单测锁定，防止移植到着色器时抄错符号；
 * 2. 供后续「点击画面 → 反查源坐标」等交互复用。
 *
 * 约定：不包含每侧 3×3 基矩阵（yaw/pitch）与 `mirror`/`rotation`；这些是姿态参数，
 * 在 M3 的渲染器里叠加。本类只实现「正视（无旋转）→ 鱼眼源像素」这一段。
 */
object FisheyeProjection {

    const val SOURCE_WIDTH = 960
    const val SOURCE_HEIGHT = 768
    const val CENTER_X = 480.0
    const val CENTER_Y = 384.0

    /** 焦距（像素）。 */
    const val FOCAL_PX = 276.060726575157

    /** 径向三次项系数：`r = FOCAL * (theta + RADIAL_K * theta³)`。 */
    const val RADIAL_K = -0.026521051631816894

    /** 水平视场（度）。 */
    const val FOV_DEG = 110.0

    /** 网格生成时的最大极角（弧度，≈99°）。 */
    const val THETA_LIMIT_RAD = 1.727876

    /** 源采样裁剪范围（像素）。 */
    const val CLAMP_MIN = 1.0
    const val CLAMP_MAX_U = 958.0
    const val CLAMP_MAX_V = 766.0

    /** `tan(FOV/2)`。 */
    val HALF_FOV_TAN: Double = tan(Math.toRadians(FOV_DEG) * 0.5)

    /** 投影结果：源像素坐标（未加 0.5 的采样中心偏移，即着色器里的 `fish`）。 */
    data class Pixel(
        val u: Double,
        val v: Double,
        /** 是否触发了 `[1, 958] × [1, 766]` 裁剪。 */
        val clamped: Boolean,
    )

    /**
     * 屏幕归一化坐标 → 鱼眼源像素。
     *
     * @param ndcX 归一化横向坐标（-1..1，右为正），内部先除以 [zoom]
     * @param ndcY 归一化纵向坐标（-1..1，下为正，与屏幕坐标一致）
     * @param zoom 缩放（默认 1.0；乐盯默认 0.85 表示略放大）
     * @param aspect 输出窗口宽高比（宽/高）；`<= 0` 时按 1 处理
     */
    fun projectNdc(ndcX: Double, ndcY: Double, zoom: Double = 1.0, aspect: Double = 1.0): Pixel {
        val z = if (zoom > 0.0) zoom else 1.0
        val a = if (aspect > 0.0) aspect else 1.0
        val x = (ndcX / z) * HALF_FOV_TAN
        val y = (ndcY / z) * HALF_FOV_TAN / a
        val radius = hypot(x, y)
        val theta = atan(radius)
        val r = radiusPx(theta)
        val scale = if (radius > 1e-9) r / radius else FOCAL_PX
        val fishU = CENTER_X + x * scale
        val fishV = CENTER_Y + y * scale
        val cu = fishU.coerceIn(CLAMP_MIN, CLAMP_MAX_U)
        val cv = fishV.coerceIn(CLAMP_MIN, CLAMP_MAX_V)
        return Pixel(cu, cv, cu != fishU || cv != fishV)
    }

    /**
     * 屏幕 UV（`(0,0)` 左上角，`(1,1)` 右下角）→ 鱼眼源像素。
     *
     * 与着色器顶点阶段等价：`ndcX = 2u - 1`，`ndcY = 2v - 1`（`ndcY` 下为正）。
     */
    fun projectScreen(u: Double, v: Double, zoom: Double = 1.0, aspect: Double = 1.0): Pixel =
        projectNdc(u * 2.0 - 1.0, v * 2.0 - 1.0, zoom, aspect)

    /**
     * Offline projection gate for the known 960×768 model, not a calibration process or render path.
     * Unknown calibration / source geometry / nonfinite inputs cannot be substituted for a valid view.
     */
    fun projectVerifiedScreen(
        sourceWidth: Int,
        sourceHeight: Int,
        calibrationConfirmed: Boolean,
        u: Double,
        v: Double,
        zoom: Double,
        aspect: Double,
    ): Pixel? {
        if (!calibrationConfirmed || sourceWidth != SOURCE_WIDTH || sourceHeight != SOURCE_HEIGHT ||
            !u.isFinite() || !v.isFinite() || u !in 0.0..1.0 || v !in 0.0..1.0 ||
            !zoom.isFinite() || !aspect.isFinite() || zoom <= 0.0 || aspect <= 0.0
        ) return null
        // Extremely small/large values can still overflow even if the inputs were finite.
        return projectScreen(u, v, zoom, aspect).takeIf { it.u.isFinite() && it.v.isFinite() }
    }

    /** 极角 → 鱼眼源半径（像素）：`FOCAL * (theta + RADIAL_K * theta³)`。 */
    fun radiusPx(theta: Double): Double = FOCAL_PX * (theta + RADIAL_K * theta * theta * theta)

    /** 水平镜像后的屏幕 U。 */
    fun mirrorU(u: Double): Double = 1.0 - u
}
