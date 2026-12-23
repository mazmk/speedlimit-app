package com.mazmk.speedbreaker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledApp(
    val packageName: String,
    val uid: Int,
    val label: String,
    /** Part of Android and without a launcher icon, so most people don't know it by name. */
    val isBackgroundSystemApp: Boolean,
    /** Labels of other apps with the same UID. Android can't tell their traffic apart. */
    val sharesUidWith: List<String> = emptyList(),
)

/** Every app that may use the internet, sorted by name. */
suspend fun loadInstalledApps(context: Context): List<InstalledApp> = withContext(Dispatchers.IO) {
    val packages = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val withIcon = packages.queryIntentActivities(launcher, 0)
        .mapTo(mutableSetOf()) { it.activityInfo.packageName }
    val apps = packages.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        .filter { it.packageName != context.packageName }
        .filter { it.requestedPermissions.orEmpty().contains(Manifest.permission.INTERNET) }
        .mapNotNull { it.applicationInfo }
        .map {
            InstalledApp(
                it.packageName,
                it.uid,
                it.loadLabel(packages).toString(),
                it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.packageName !in withIcon,
            )
        }
    val byUid = apps.groupBy { it.uid }
    apps.map { app ->
        app.copy(sharesUidWith = byUid.getValue(app.uid).filter { it !== app }.map { it.label })
    }.sortedBy { it.label.lowercase() }
}
