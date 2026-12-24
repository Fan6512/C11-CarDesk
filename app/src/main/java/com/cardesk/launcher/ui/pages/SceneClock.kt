package com.cardesk.launcher.ui.pages

import android.content.Context
import android.provider.Settings
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 桌面右上角天气块左侧的「大时间 + 日期」。
 *
 * 格式照电视桌面（Aerial）来：
 * - 时间 `H:mm`，系统设成 12 小时制就用 `h:mm`（不补 AM/PM，与 tvOS 一致）；
 * - 日期用系统 locale 的最佳格式，中文下是「12月9日 星期三」。
 *
 * 只在「用原车的状态栏与 Dock」打开时显示 —— 自绘状态栏自己有时间，
 * 两边同时出现会重复。
 *
 * 格式化器按「12/24 小时制 + locale」缓存，locale 或系统设置变了才重建；
 * [SimpleDateFormat] 非线程安全，这里只在主线程 `onDraw` 里用。
 */
object SceneClock {

    private var key: String = ""
    private var time: SimpleDateFormat? = null
    private var date: SimpleDateFormat? = null

    private fun prepare(context: Context) {
        val locale = Locale.getDefault()
        val twelve = runCatching {
            Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        }.getOrNull() == "12"
        val k = (if (twelve) "12h|" else "24h|") + locale.toLanguageTag()
        if (k == key) return
        key = k

        time = SimpleDateFormat(if (twelve) "h:mm" else "H:mm", locale)

        // zh 的最佳格式会把星期直接粘在日期后面（「12月9日星期三」），
        // 与电视桌面一样插一个空格隔开。
        val pattern = runCatching {
            DateFormat.getBestDateTimePattern(locale, "MMMMdEEEE")
                .replace(Regex("(?<=[^\\s,，'])EEEE"), " EEEE")
                .replace(Regex("EEEE(?=[^\\s,，'])"), "EEEE ")
        }.getOrNull() ?: "M月d日 EEEE"
        date = SimpleDateFormat(pattern, locale)
    }

    fun timeText(context: Context): String {
        prepare(context)
        return time?.format(Date()) ?: "--:--"
    }

    fun dateText(context: Context): String {
        prepare(context)
        val solar = date?.format(Date()) ?: ""
        // 第三百四十轮：公历后面接农历（「12月9日 星期三 冬月初一」），照用户截图。
        // 农历算不出来（超出 1900~2100）就只显示公历，不留半个空格。
        val lunar = runCatching { com.cardesk.launcher.core.lunar.LunarDay.text() }
            .getOrDefault("")
        return when {
            solar.isEmpty() -> lunar
            lunar.isEmpty() -> solar
            else -> "$solar $lunar"
        }
    }
}
