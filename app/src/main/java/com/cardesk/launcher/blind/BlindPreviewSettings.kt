package com.cardesk.launcher.blind

/**
 * Saved local presentation preferences ONLY. No permission, device evidence, live-mode flag,
 * vehicle command, camera handle or frame can be represented by this versioned record.
 */
internal data class BlindPreviewSettings(
    val normal: Windows = Windows(),
    val narrow: Windows = Windows(),
    val rain: Windows = Windows(),
    val showDelayMs: Int = 0,
    val hideDelayMs: Int = 2_000,
    val releaseInPark: Boolean = true,
    val corrected: Boolean = true,
    val source: Source = Source.AUTO,
    val decoder: Decoder = Decoder.AUTO,
    val quality: Quality = Quality.BALANCED,
    val standbyOptimize: Boolean = true,
) {
    enum class Mode { NORMAL, NARROW, RAIN }
    enum class Source(val label: String) {
        AUTO("自动识别"), RING("原车环影读取"), SIDES("原车侧视推流"),
    }
    enum class Decoder(val label: String) { AUTO("自动"), HARDWARE("优先硬解"), SOFTWARE("优先软解") }
    enum class Quality(val label: String) { HIGH("高清晰"), BALANCED("均衡"), SMOOTH("流畅") }

    data class Window(
        val x: Int = 4, val y: Int = 20, val width: Int = 34, val height: Int = 42,
        val yaw: Int = 0, val pitch: Int = 0, val zoom: Int = 85,
        val mirror: Boolean = false, val rotation: Int = 0,
    ) {
        fun normalized(): Window {
            val w = width.coerceIn(15, 85)
            val h = height.coerceIn(15, 85)
            return copy(
                x = x.coerceIn(0, 100 - w), y = y.coerceIn(0, 100 - h), width = w, height = h,
                yaw = yaw.coerceIn(-90, 90), pitch = pitch.coerceIn(-45, 45), zoom = zoom.coerceIn(50, 200),
                rotation = rotation.takeIf { it in listOf(0, 90, 180, 270) } ?: 0,
            )
        }
    }

    data class Windows(val left: Window = Window(), val right: Window = Window(x = 62), val syncSize: Boolean = false) {
        fun normalized(): Windows {
            val l = left.normalized()
            val r = if (syncSize) right.copy(width = l.width, height = l.height).normalized() else right.normalized()
            return copy(left = l, right = r)
        }

        fun withWindow(isLeft: Boolean, window: Window): Windows {
            val changed = window.normalized()
            val updated = if (isLeft) copy(left = changed) else copy(right = changed)
            if (!syncSize) return updated.normalized()
            return if (isLeft) updated.normalized()
            else updated.copy(left = left.copy(width = changed.width, height = changed.height)).normalized()
        }
    }

    fun windows(mode: Mode): Windows = when (mode) {
        Mode.NORMAL -> normal
        Mode.NARROW -> narrow
        Mode.RAIN -> rain
    }

    fun withWindows(mode: Mode, windows: Windows): BlindPreviewSettings = when (mode) {
        Mode.NORMAL -> copy(normal = windows.normalized())
        Mode.NARROW -> copy(narrow = windows.normalized())
        Mode.RAIN -> copy(rain = windows.normalized())
    }

    fun normalized(): BlindPreviewSettings = copy(
        normal = normal.normalized(), narrow = narrow.normalized(), rain = rain.normalized(),
        showDelayMs = showDelayMs.coerceIn(0, BlindSpotPolicy.MAX_SHOW_DELAY_MS),
        hideDelayMs = hideDelayMs.coerceIn(0, BlindSpotPolicy.MAX_OFF_DELAY_MS),
    )

    companion object {
        const val PREF_KEY = "blind_preview_settings_v1"

        private fun Window.wire() = listOf(x, y, width, height, yaw, pitch, zoom, if (mirror) 1 else 0, rotation).joinToString(",")
        private fun Windows.wire() = "${left.wire()};${right.wire()};${if (syncSize) 1 else 0}"
        private fun Boolean.wire() = if (this) "1" else "0"
        private fun flag(s: String): Boolean = when (s) { "1" -> true; "0" -> false; else -> error("bad flag") }
        private fun window(s: String): Window {
            val v = s.split(",")
            require(v.size == 9)
            return Window(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3].toInt(), v[4].toInt(),
                v[5].toInt(), v[6].toInt(), flag(v[7]), v[8].toInt()).normalized()
        }
        private fun windows(s: String): Windows {
            val v = s.split(";")
            require(v.size == 3)
            return Windows(window(v[0]), window(v[1]), flag(v[2])).normalized()
        }
        fun encode(settings: BlindPreviewSettings): String {
            val s = settings.normalized()
            return listOf("v1", s.normal.wire(), s.narrow.wire(), s.rain.wire(),
                s.showDelayMs.toString(), s.hideDelayMs.toString(), s.releaseInPark.wire(),
                s.corrected.wire(), s.source.name, s.decoder.name, s.quality.name, s.standbyOptimize.wire()).joinToString("|")
        }

        fun decode(raw: String): BlindPreviewSettings {
            if (raw.length > 1024) return BlindPreviewSettings()
            return runCatching {
                val v = raw.split("|")
                require(v.size == 12 && v[0] == "v1")
                BlindPreviewSettings(windows(v[1]), windows(v[2]), windows(v[3]), v[4].toInt(), v[5].toInt(),
                    flag(v[6]), flag(v[7]), Source.valueOf(v[8]), Decoder.valueOf(v[9]), Quality.valueOf(v[10]), flag(v[11])).normalized()
            }.getOrDefault(BlindPreviewSettings())
        }
    }
}

/** A dialog owns a draft. Only explicit Save commits one atomic preference; Cancel/reset alone never persist. */
internal class BlindPreviewEdit(saved: BlindPreviewSettings, private val write: (BlindPreviewSettings) -> Unit) {
    var draft: BlindPreviewSettings = saved.normalized()
        private set
    private var finished = false
    fun modify(update: (BlindPreviewSettings) -> BlindPreviewSettings) {
        if (!finished) draft = update(draft).normalized()
    }
    fun save() { if (!finished) { write(draft); finished = true } }
    fun cancel() { finished = true }
}
