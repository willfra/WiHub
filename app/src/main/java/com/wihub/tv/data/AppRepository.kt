package com.wihub.tv.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.provider.Settings

data class InstalledApp(
    val packageName: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
    val launchIntent: Intent
)

data class TvInputSource(
    val id: String,
    val title: String,
    val subtitle: String,
    val type: Int,
    val isLiveTvApp: Boolean = false
)

class AppRepository(private val context: Context) {

    private val preferredOrder = listOf(
        "org.smarttube.stable",
        "app.opentv",
        "com.android.vending",
        "com.netflix.ninja",
        "com.amazon.amazonvideo.livingroom",
        "com.google.android.youtube.tv",
        "com.spotify.tv.android",
        "com.android.tv.settings"
    )

    fun loadInstalledApps(
        hiddenPackages: Set<String>,
        customOrder: List<String> = emptyList()
    ): List<InstalledApp> {
        val pm = context.packageManager
        val found = LinkedHashMap<String, ResolveInfo>()

        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        pm.queryIntentActivities(leanbackIntent, PackageManager.MATCH_ALL).forEach { ri ->
            val pkg = ri.activityInfo.packageName
            if (pkg !in hiddenPackages && !found.containsKey(pkg)) {
                found[pkg] = ri
            }
        }

        val normalIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(normalIntent, PackageManager.MATCH_ALL).forEach { ri ->
            val pkg = ri.activityInfo.packageName
            if (pkg !in hiddenPackages && !found.containsKey(pkg)) {
                found[pkg] = ri
            }
        }

        val apps = found.values.mapNotNull { ri ->
            val pkg = ri.activityInfo.packageName
            val launch = pm.getLeanbackLaunchIntentForPackage(pkg)
                ?: pm.getLaunchIntentForPackage(pkg)
                ?: return@mapNotNull null

            val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            val banner = runCatching { ri.activityInfo.loadBanner(pm) }.getOrNull()
                ?: runCatching { pm.getApplicationBanner(pkg) }.getOrNull()
            val icon = runCatching { ri.loadIcon(pm) }.getOrNull()

            InstalledApp(
                packageName = pkg,
                label = label,
                banner = banner,
                icon = icon,
                launchIntent = launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }

        return sortApps(apps, customOrder, preferredOrder)
    }

    companion object {
        fun <T> sortByOrder(
            items: List<T>,
            keySelector: (T) -> String,
            labelSelector: (T) -> String,
            customOrder: List<String>,
            preferredOrder: List<String> = emptyList()
        ): List<T> {
            val customRank = customOrder.withIndex().associate { it.value to it.index }
            val prefRank = preferredOrder.withIndex().associate { it.value to it.index }
            return items.sortedWith(
                compareBy<T> { item ->
                    val key = keySelector(item)
                    customRank[key]?.let { it }
                        ?: prefRank[key]?.let { 10_000 + it }
                        ?: 20_000
                }.thenBy { labelSelector(it).lowercase() }
            )
        }

        fun sortApps(
            apps: List<InstalledApp>,
            customOrder: List<String>,
            preferredOrder: List<String> = emptyList()
        ): List<InstalledApp> = sortByOrder(
            items = apps,
            keySelector = { it.packageName },
            labelSelector = { it.label },
            customOrder = customOrder,
            preferredOrder = preferredOrder
        )

        fun canUninstall(context: Context, packageName: String): Boolean {
            val appInfo = runCatching {
                context.packageManager.getApplicationInfo(packageName, 0)
            }.getOrNull() ?: return false
            val isProtectedSystemApp =
                (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            return !isProtectedSystemApp
        }

        fun launchUninstall(activity: Activity, packageName: String): Boolean {
            if (!canUninstall(activity, packageName)) return false
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                activity.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }

    fun canUninstall(context: Context = this.context, packageName: String): Boolean =
        Companion.canUninstall(context, packageName)

    fun launchUninstall(activity: Activity, packageName: String): Boolean =
        Companion.launchUninstall(activity, packageName)

    fun loadTvInputs(): List<TvInputSource> {
        val result = mutableListOf<TvInputSource>()

        // Always include Live TV app entry if available on TCL / Android TV
        val pm = context.packageManager
        if (pm.getLeanbackLaunchIntentForPackage("com.tcl.tv") != null ||
            pm.getLaunchIntentForPackage("com.tcl.tv") != null
        ) {
            result.add(
                TvInputSource(
                    id = "com.tcl.tv",
                    title = "TV Digital",
                    subtitle = "Sintonizador da TV",
                    type = TvInputInfo.TYPE_TUNER,
                    isLiveTvApp = true
                )
            )
        }

        val mgr = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
        val inputs = runCatching { mgr?.tvInputList.orEmpty() }.getOrDefault(emptyList())
        inputs.filter { it.isPassthroughInput }.forEach { info ->
            val label = info.loadLabel(context)?.toString()?.trim().orEmpty()
                .ifEmpty { defaultInputLabel(info.type) }
            val subtitle = when (info.type) {
                TvInputInfo.TYPE_HDMI -> "Entrada HDMI"
                TvInputInfo.TYPE_COMPOSITE -> "Entrada AV"
                TvInputInfo.TYPE_COMPONENT -> "Componente"
                else -> "Entrada externa"
            }
            result.add(
                TvInputSource(
                    id = info.id,
                    title = label,
                    subtitle = subtitle,
                    type = info.type
                )
            )
        }

        return result
    }

    fun launchInput(source: TvInputSource): Boolean {
        return runCatching {
            if (source.isLiveTvApp) {
                val intent = context.packageManager.getLeanbackLaunchIntentForPackage(source.id)
                    ?: context.packageManager.getLaunchIntentForPackage(source.id)
                    ?: return false
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } else {
                val uri: Uri = TvContract.buildChannelUriForPassthroughInput(source.id)
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }
        }.getOrDefault(false)
    }

    fun launchPackage(packageName: String): Boolean {
        return runCatching {
            val pm = context.packageManager
            val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
                ?: pm.getLaunchIntentForPackage(packageName)
                ?: return false
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun openTvSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun defaultInputLabel(type: Int): String = when (type) {
        TvInputInfo.TYPE_HDMI -> "HDMI"
        TvInputInfo.TYPE_COMPOSITE -> "AV"
        else -> "Entrada"
    }
}
