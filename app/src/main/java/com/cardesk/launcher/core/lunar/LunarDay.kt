package com.cardesk.launcher.core.lunar

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 农历日期（只算「月 + 日」，不算节气、生肖）。
 *
 * 桌面大时间上面那行要显示「12月9日 星期三 冬月初一」，农历就靠这里算。
 *
 * ## 算法
 *
 * 经典查表法：`LUNAR_INFO` 里每个 `Int` 编码一年的农历信息 ——
 *
 * ```
 * bit 16      闰月大小（1 = 30 天，0 = 29 天；无闰月时无意义）
 * bit 15..4   正月..十二月的大小（1 = 30 天，0 = 29 天）
 * bit 3..0    闰月月份（0 = 该年无闰月）
 * ```
 *
 * 以 **1900-01-31（农历 1900 正月初一）** 为锚点，把「距锚点的天数」
 * 按 [yearDays] / [monthDays] 逐级扣减，扣到哪个月就是哪个月。
 *
 * ## 为什么不用系统 API
 *
 * 车机是 Android 9，系统只给公历；农历要么自己算，要么塞一张逐日表（几万行）。
 * 查表法 200 行以内、结果和手机日历一致，性价比最高。
 *
 * 不支持 1900 以前 / 2100 以后（超出表范围时退回空串，桌面就不显示农历，
 * 不会画出一个错的日子）。
 */
object LunarDay {

    /** 1900..2100 每年一项（共 201 项）。 */
    private val LUNAR_INFO = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
        0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0,
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6,
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x055c0, 0x0ab60, 0x096d5, 0x092e0,
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0,
        0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252,
        0x0d520, // 2100
    )

    private const val BASE_YEAR = 1900

    /** 锚点：公历 1900-01-31 = 农历 1900 正月初一。 */
    private val BASE_DATE: LocalDate = LocalDate.of(1900, 1, 31)

    private val MONTH_NAMES = arrayOf(
        "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "冬月", "腊月",
    )

    private val DIGITS = arrayOf("一", "二", "三", "四", "五", "六", "七", "八", "九", "十")

    /** 该年闰哪个月（0 = 无闰月）。 */
    private fun leapMonth(year: Int): Int = LUNAR_INFO[year - BASE_YEAR] and 0xF

    /** 闰月天数（无闰月返回 0）。 */
    private fun leapDays(year: Int): Int {
        if (leapMonth(year) == 0) return 0
        return if ((LUNAR_INFO[year - BASE_YEAR] and 0x10000) != 0) 30 else 29
    }

    /** 该年某月（非闰）的天数。 */
    private fun monthDays(year: Int, month: Int): Int =
        if ((LUNAR_INFO[year - BASE_YEAR] and (0x10000 shr month)) == 0) 29 else 30

    /** 该年总天数（含闰月）。 */
    private fun yearDays(year: Int): Int {
        var sum = 348 // 12 × 29
        var bit = 0x8000
        while (bit > 0x8) {
            if ((LUNAR_INFO[year - BASE_YEAR] and bit) != 0) sum += 1
            bit = bit shr 1
        }
        return sum + leapDays(year)
    }

    /** 日名：1 → 初一，20 → 二十，30 → 三十。 */
    private fun dayName(day: Int): String = when {
        day == 10 -> "初十"
        day == 20 -> "二十"
        day == 30 -> "三十"
        day < 10 -> "初" + DIGITS[day - 1]
        day < 20 -> "十" + DIGITS[day - 11]
        day < 30 -> "廿" + DIGITS[day - 21]
        else -> ""
    }

    /**
     * 农历「月 + 日」，例如 `冬月初一`。
     *
     * @param date 公历日期，默认今天
     * @return 超出 1900..2100 时返回空串
     */
    fun text(date: LocalDate = LocalDate.now()): String {
        val year = date.year
        if (year < BASE_YEAR || year > BASE_YEAR + LUNAR_INFO.size - 1) return ""
        var offset = ChronoUnit.DAYS.between(BASE_DATE, date).toInt()
        if (offset < 0) return ""

        var y = BASE_YEAR
        while (y <= BASE_YEAR + LUNAR_INFO.size - 1) {
            val yd = yearDays(y)
            if (offset < yd) break
            offset -= yd
            y++
        }
        if (y > BASE_YEAR + LUNAR_INFO.size - 1) return ""

        val leap = leapMonth(y)
        var month = 1
        var isLeap = false
        while (month <= 12) {
            val days = if (isLeap) leapDays(y) else monthDays(y, month)
            if (offset < days) break
            offset -= days
            // 过完普通月后，如果这个月是闰月，紧接着再走一遍闰月
            if (!isLeap && leap == month) {
                isLeap = true
            } else {
                if (isLeap) isLeap = false
                month++
            }
        }
        if (month > 12) return ""

        val prefix = if (isLeap) "闰" else ""
        return prefix + MONTH_NAMES[month - 1] + dayName(offset + 1)
    }
}
