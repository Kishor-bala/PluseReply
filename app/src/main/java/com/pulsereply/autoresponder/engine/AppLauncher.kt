package com.pulsereply.autoresponder.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.pulsereply.autoresponder.model.LaunchableApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object AppLauncher {

    private val aliases = mapOf(
        "wa" to "com.whatsapp",
        "whatsapp" to "com.whatsapp",
        "whatsapp business" to "com.whatsapp.w4b",
        "wa business" to "com.whatsapp.w4b",
        "insta" to "com.instagram.android",
        "ig" to "com.instagram.android",
        "instagram" to "com.instagram.android",
        "gmail" to "com.google.android.gm",
        "mail" to "com.google.android.gm",
        "email" to "com.google.android.gm",
        "telegram" to "org.telegram.messenger",
        "tg" to "org.telegram.messenger"
    )

    @Volatile
    private var cachedApps: List<LaunchableApp> = emptyList()

    suspend fun loadLaunchableApps(context: Context, forceRefresh: Boolean = false): List<LaunchableApp> {
        if (!forceRefresh && cachedApps.isNotEmpty()) return cachedApps
        return withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
            val seen = HashSet<String>()
            val list = ArrayList<LaunchableApp>(resolved.size)
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == context.packageName || !seen.add(pkg)) continue
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isNotEmpty()) {
                    list.add(LaunchableApp(pkg, label))
                }
            }
            list.sortBy { it.label.lowercase() }
            cachedApps = list
            list
        }
    }

    fun launchPackage(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    suspend fun launchByQuery(context: Context, rawQuery: String): LaunchableApp? {
        val q = rawQuery.trim().lowercase()
        if (q.isEmpty()) return null

        // 1. Direct alias match
        val aliasPkg = aliases[q]
        if (aliasPkg != null && launchPackage(context, aliasPkg)) {
            return LaunchableApp(aliasPkg, q.replaceFirstChar { it.uppercase() })
        }

        // 2. Search installed launchable apps
        val apps = loadLaunchableApps(context)
        val exact = apps.firstOrNull { it.label.equals(q, ignoreCase = true) }
        val starts = exact ?: apps.firstOrNull { it.label.lowercase().startsWith(q) }
        val contains = starts ?: apps.firstOrNull { it.label.lowercase().contains(q) }

        if (contains != null && launchPackage(context, contains.packageName)) {
            return contains
        }
        return null
    }
}
