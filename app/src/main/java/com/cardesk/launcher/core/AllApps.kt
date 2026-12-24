package com.cardesk.launcher.core

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.text.Collator
import java.util.Locale

/**
 * 「所有应用」抽屉的数据层（2.0.18）。
 *
 * ## 口径
 *
 * - 只列**有启动入口**的应用（`ACTION_MAIN` + `CATEGORY_LAUNCHER`），
 *   没有图标的系统服务不进来；
 * - **自动隐藏系统应用**（`FLAG_SYSTEM` / `FLAG_UPDATED_SYSTEM_APP`）；
 * - 用户可以把某个系统应用**加进白名单**让它一直显示（键 `all_apps_system_allow`）。
 *
 * 车机的系统应用很多（几十个电话/设置/诊断类），全列出来会把用户自己装的应用
 * 埋掉，所以默认关掉；白名单给「我就想要那个」的场景留口子。
 *
 * 纯查询，不持有 Context，图标由 UI 层按需加载。
 */
object AllApps {

    /**
     * 一个应用。
     *
     * @param pkg 包名（唯一键）
     * @param label 显示名（取 `getApplicationLabel`，取不到用包名）
     * @param isSystem 是否系统应用（系统应用默认隐藏）
     */
    data class Entry(
        val pkg: String,
        val label: String,
        val isSystem: Boolean,
    )

    /**
     * 查全部可启动应用（含系统应用），按中文拼音排序。
     *
     * 同一个包有多个 launcher activity 时只保留第一个，避免列表里出现重复项。
     */
    fun queryAll(context: Context): List<Entry> {
        val pm = context.packageManager
        val self = context.packageName
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        val seen = HashSet<String>(resolved.size)
        val out = ArrayList<Entry>(resolved.size)
        for (ri in resolved) {
            val ai = runCatching { ri.activityInfo?.applicationInfo }.getOrNull() ?: continue
            val pkg = ai.packageName ?: continue
            if (pkg == self) continue
            if (!seen.add(pkg)) continue
            val sys = (ai.flags and (
                ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                )) != 0
            val label = runCatching { pm.getApplicationLabel(ai).toString() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: pkg
            out.add(Entry(pkg, label, sys))
        }
        val collator = Collator.getInstance(Locale.CHINA)
        out.sortWith(compareBy(collator) { it.label })
        return out
    }

    /** 当前应该显示的应用：用户应用全部显示 + 白名单里的系统应用。 */
    fun visible(all: List<Entry>, allow: Set<String>): List<Entry> =
        all.filter { !it.isSystem || it.pkg in allow }

    /** 解析白名单字符串（逗号/空格/换行分隔都认）。 */
    fun parseAllow(raw: String?): Set<String> =
        raw.orEmpty()
            .split(',', '，', ' ', '\n', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    /** 白名单写回字符串（排序后拼逗号，便于 diff 看变化）。 */
    fun encodeAllow(set: Set<String>): String = set.filter { it.isNotBlank() }.sorted().joinToString(",")

    /** 启动一个应用。返回 false 表示它没有启动入口（比如纯服务）。 */
    fun launch(context: Context, pkg: String): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(i) }.isSuccess
    }
}
