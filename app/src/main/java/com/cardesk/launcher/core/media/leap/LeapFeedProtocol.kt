package com.cardesk.launcher.core.media.leap

import org.json.JSONObject

/**
 * 「歌名 / 封面投到中控与仪表」的协议层（纯逻辑，可 JVM 单测）。
 *
 * ## 为什么是中控「认槽位」
 *
 * 车机的中控卡片和仪表**不认包名，认槽位号**：它拿 `LAST_PLAY_MEDIA_TYPE`
 * 里那个数字判断「现在是哪家在放」。所以要把第三方的歌名显示上去，必须
 * **占一个槽位**，而这个槽位对应的 App **必须没装** —— 装了的话车机会去问那家
 * 「你播到哪了」，问不到就出现「歌名和声音对不上」或「暂停后拉不起来」。
 *
 * 逆向 `com.findn.wheelmaster` 得到的槽位表：
 *
 * | 槽位 | 音乐 App | 包名 |
 * |---|---|---|
 * | 7 | 网易云 | `com.netease.cloudmusic.iot` / `com.netease.cloudmusic` |
 * | 13 | 咪咕 | `com.migu.car.music` / `com.migu.music` |
 * | 29 | QQ 音乐车机 | `com.tencent.qqmusiccar` / `com.tencent.qqmusic` |
 *
 * 选择顺序固定 7 → 13 → 29，取**第一个没装**的。
 *
 * ## 投递用的两套 extras
 *
 * 原版同时发四条广播（两条同名、两条不同名）：
 *
 * ```
 * com.leapmotor.transfer.MEDIA.INFO     extras: info=<JSON> [bitmap=<byte[]>]
 * com.leapmotor.action.MEDIA.INFO       extras: content=<JSON>
 * com.leapmotor.action.MEDIA.INFO.LAUNCHER   extras: content=<JSON>
 * ```
 *
 * JSON 结构（逐字段照抄 `MediaInfo.beanJson`）：
 *
 * ```json
 * {"data":{"type":7,"state":3,"title":"…","name":"…","artist":"…","albumId":"",
 *          "duration":0,"imagUrl":"","uniqueId":""},
 *  "detail":{"format":"","length":12345,"offset":12345},
 *  "type":"music"}
 * ```
 *
 * `detail.length/offset` 是**封面字节数**（车机按它去 `bitmap` 里切）。
 */
object LeapFeedProtocol {

    /** 进来的广播（原车自己的上报，原版用它判断要不要让位）。 */
    const val A_IN = "com.leapmotor.transfer.MEDIA.INFO"

    /** 送去中控卡片。 */
    const val A_HMI = "com.leapmotor.action.MEDIA.INFO"

    /** 送去桌面启动器（部分固件的中控卡片走这条）。 */
    const val A_LAUNCHER = "com.leapmotor.action.MEDIA.INFO.LAUNCHER"

    /** 中控的宿主包名（原版把它作为其中一条定向广播的目标）。 */
    const val PKG_HMI = "com.leapmotor.multimedia"

    /** 原车自己的多媒体（已经在显示时我们要让位）。 */
    const val PKG_STOCK = "com.leapmotor.multimedia"

    /** 原车内置酷狗（同样自己会显示）。 */
    const val PKG_STOCK_KUGOU = "com.leapmotor.kugou"

    /** 槽位：网易云。 */
    const val SLOT_NETEASE = 7

    /** 槽位：咪咕。 */
    const val SLOT_MIGU = 13

    /** 槽位：QQ 音乐车机。 */
    const val SLOT_QQ = 29

    /** 全部候选槽位（顺序有意义）。 */
    val SLOTS = intArrayOf(SLOT_NETEASE, SLOT_MIGU, SLOT_QQ)

    /** 槽位 → 候选包名。 */
    fun packagesOf(slot: Int): List<String> = when (slot) {
        SLOT_NETEASE -> listOf("com.netease.cloudmusic.iot", "com.netease.cloudmusic")
        SLOT_MIGU -> listOf("com.migu.car.music", "com.migu.music")
        SLOT_QQ -> listOf("com.tencent.qqmusiccar", "com.tencent.qqmusic")
        else -> emptyList()
    }

    /** 槽位 → 人读的名字。 */
    fun slotName(slot: Int): String = when (slot) {
        SLOT_NETEASE -> "网易云"
        SLOT_MIGU -> "咪咕"
        SLOT_QQ -> "QQ音乐"
        else -> "槽位 $slot"
    }

    /**
     * 挑一个槽位。
     *
     * @param installed 已安装包名的判定函数
     * @param preferred 用户指定（0 = 自动）
     * @return 槽位号；用户指定的不可用时会回落到自动
     */
    fun pickSlot(installed: (String) -> Boolean, preferred: Int = 0): Int {
        if (preferred != 0) {
            val pkgs = packagesOf(preferred)
            if (pkgs.isNotEmpty() && pkgs.none { installed(it) }) return preferred
        }
        for (slot in SLOTS) {
            if (packagesOf(slot).none { installed(it) }) return slot
        }
        // 三个都装了：仍然用 7（网易云）。这时歌名可能对不上声音，
        // 设置页会把「槽位」那行标红，用户改成「咪咕 / QQ音乐」自己试。
        return SLOT_NETEASE
    }

    /**
     * 这个槽位是不是「保住控制权」的槽位。
     *
     * 原版 `Core.typeKeepsControl`：7 和 13 不用把 `LAST_PLAY_MEDIA_TYPE` 打回 65535，
     * 其它（29）要在 400ms 后打回，否则原车会认为「QQ 音乐在放」而抢走按键。
     */
    fun keepsControl(slot: Int): Boolean = slot == SLOT_NETEASE || slot == SLOT_MIGU

    /** 拼 `info` JSON（字段顺序与原版一致，便于对着日志逐字比）。 */
    fun buildInfo(
        slot: Int,
        state: Int,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        coverBytes: Int,
    ): String {
        val data = JSONObject()
            .put("type", slot)
            .put("state", state)
            .put("title", cut(title))
            .put("name", cut(title))
            .put("artist", cut(artist))
            .put("albumId", cut(album))
            .put("duration", if (durationMs > 0) durationMs.toInt() else 0)
            .put("imagUrl", "")
            .put("uniqueId", "")
        val detail = JSONObject()
            .put("format", "")
            .put("length", coverBytes)
            .put("offset", coverBytes)
        return JSONObject()
            .put("data", data)
            .put("detail", detail)
            .put("type", "music")
            .toString()
    }

    /** 标题里的换行会打散中控的排版（原版 `cut` 就是干这个）。 */
    fun cut(text: String): String = text.replace("\n", " ").replace("\r", " ").trim()
}
