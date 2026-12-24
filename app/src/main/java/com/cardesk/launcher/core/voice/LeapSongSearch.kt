package com.cardesk.launcher.core.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaSources

/**
 * 语音点歌的**接口通道**（P2 / P4 共用）。
 *
 * ## 三档
 *
 * | 档 | 手段 | 适用 |
 * |---|---|---|
 * | 接口 | 广播 / 私有 intent | 酷我车机版、QQ 音乐车机版 |
 * | 系统搜索 | `android.media.action.MEDIA_PLAY_FROM_SEARCH` | 支持媒体搜索的播放器 |
 * | 界面点歌 | 无障碍：找搜索框 → 输入 → 点结果 | 都没有接口的（网易云车机 / 酷狗） |
 *
 * 前两档不依赖任何权限；第三档在 [com.cardesk.launcher.core.a11y.LeapA11y] 里。
 *
 * ## 酷我的接口（逆向 `KwApi`）
 *
 * ```
 * action: cn.kuwo.kwmusicauto.action.SEARCH_MUSIC
 * package: cn.kuwo.kwmusicauto（或 cn.kuwo.autolite）
 * extras: name=<歌名>  singer=<歌手，可省>
 * ```
 *
 * ## QQ 音乐车机版
 *
 * 没有点歌广播，只有界面（`etSearch` / `song_info_item_name`），
 * 所以只能走第三档 —— 但 [MEDIA_PLAY_FROM_SEARCH] 这条系统通道有时能直达。
 */
object LeapSongSearch {

    /** 酷我系列包名。 */
    val KUWO_PKGS = listOf("cn.kuwo.kwmusicauto", "cn.kuwo.autolite", "cn.kuwo.player")

    /** QQ 音乐车机版。 */
    const val PKG_QQ = "com.tencent.qqmusiccar"

    /** 网易云车机版。 */
    const val PKG_NETEASE = "com.netease.cloudmusic.iot"

    /** 点歌通道：自动。 */
    const val CHANNEL_AUTO = 0

    /** 点歌通道：只走接口。 */
    const val CHANNEL_API = 1

    /** 点歌通道：只走界面搜索。 */
    const val CHANNEL_UI = 2

    /** 「点歌」动作的系统 action（部分播放器实现了它）。 */
    private const val ACT_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH"

    /** `SearchManager.QUERY` 的字面量（compileSdk 里没有这个常量时用它）。 */
    private const val EXTRA_QUERY = "query"

    /** 目标音乐包：用户指定 → 桌面默认媒体源 → 空。 */
    fun targetPackage(context: Context, prefs: Prefs): String {
        val manual = prefs.leapVoiceMusicPkg
        if (manual.isNotEmpty()) return manual
        val id = runCatching { prefs.defaultMusicSource }.getOrDefault("")
        if (id.isEmpty()) return ""
        return runCatching {
            MediaSources.resolveDefaultPackage(id) { pkg -> installed(context, pkg) }.orEmpty()
        }.getOrDefault("")
    }

    fun installed(context: Context, pkg: String): Boolean =
        pkg.isNotEmpty() && runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }
            .getOrDefault(false)

    /**
     * 点一首歌。
     *
     * @return 人话结果（设置页「点歌测试」直接显示）
     */
    fun search(context: Context, prefs: Prefs, keyword: String): String {
        val name = keyword.trim()
        if (name.isEmpty()) return "歌名为空"
        val channel = prefs.leapVoiceSongChannel
        if (channel != CHANNEL_UI) {
            val api = viaApi(context, prefs, name)
            if (api != null) return api
            if (channel == CHANNEL_API) return "接口通道不可用（目标 App 没装或不支持）"
        }
        // 界面点歌：把 App 拉到前台，剩下的交给无障碍。
        val pkg = pickUiTarget(context, prefs)
        if (pkg.isEmpty()) return "没有可用的音乐 App"
        val started = com.cardesk.launcher.core.a11y.LeapA11y.searchByUi(context, pkg, name)
        return if (started) "界面点歌 → $pkg" else "界面点歌失败（无障碍未开启）"
    }

    /** 接口通道。返回 null = 这条通道用不了。 */
    private fun viaApi(context: Context, prefs: Prefs, name: String): String? {
        val target = targetPackage(context, prefs)

        // 酷我：点名广播，最省事
        val kuwo = KUWO_PKGS.firstOrNull { installed(context, it) && (target.isEmpty() || target == it) }
        if (kuwo != null) {
            val ok = runCatching {
                context.sendBroadcast(
                    Intent("cn.kuwo.kwmusicauto.action.SEARCH_MUSIC").apply {
                        setPackage(kuwo)
                        putExtra("name", name)
                        addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    },
                )
                true
            }.getOrElse { false }
            if (ok) {
                Logx.i(LogTags.MEDIA, "点歌：酷我接口", "name" to name, "pkg" to kuwo)
                return "酷我接口 → 《$name》"
            }
        }

        // 系统媒体搜索（QQ 音乐 / 部分播放器实现了它）
        val searchPkg = when {
            target.isNotEmpty() -> target
            installed(context, PKG_QQ) -> PKG_QQ
            else -> ""
        }
        if (searchPkg.isNotEmpty()) {
            val ok = runCatching {
                context.startActivity(
                    Intent(ACT_SEARCH).apply {
                        setPackage(searchPkg)
                        putExtra(EXTRA_QUERY, name)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
                true
            }.getOrElse { false }
            if (ok) {
                Logx.i(LogTags.MEDIA, "点歌：系统媒体搜索", "name" to name, "pkg" to searchPkg)
                return "系统搜索 → 《$name》"
            }
        }

        // 网易云车机：靠它的 search deep link（有的版本有）
        if (installed(context, PKG_NETEASE) && (target.isEmpty() || target == PKG_NETEASE)) {
            val ok = runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("orpheus://search?keyword=" + Uri.encode(name)))
                        .setPackage(PKG_NETEASE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            }.getOrElse { false }
            if (ok) return "网易云搜索 → 《$name》"
        }
        return null
    }

    /** 界面点歌的目标（必须已装）。 */
    fun pickUiTarget(context: Context, prefs: Prefs): String {
        val target = targetPackage(context, prefs)
        if (target.isNotEmpty() && installed(context, target)) return target
        return listOf(PKG_QQ, "cn.kuwo.autolite", "cn.kuwo.kwmusicauto", PKG_NETEASE, "com.kugou.android")
            .firstOrNull { installed(context, it) }
            .orEmpty()
    }

    /** 通道自检（设置页那块三段状态）。 */
    fun probe(context: Context, prefs: Prefs): String {
        val kuwo = KUWO_PKGS.firstOrNull { installed(context, it) }
        val qq = installed(context, PKG_QQ)
        val netease = installed(context, PKG_NETEASE)
        val a11y = com.cardesk.launcher.core.a11y.LeapA11y.enabled(context)
        return "酷我接口 " + (kuwo ?: "未装") +
            " · QQ " + (if (qq) "已装" else "未装") +
            " · 网易云 " + (if (netease) "已装" else "未装") +
            " · 无障碍 " + (if (a11y) "已开" else "未开")
    }
}
