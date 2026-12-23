package com.mazmk.speedlimit

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledApp(
    val packageName: String,
    val uid: Int,
    val label: String,
    val icon: Drawable,
    /** Labels of other listed apps with the same UID. Android can't tell their traffic apart. */
    val sharesUidWith: List<String>,
)

/** Apps with a launcher icon, sorted by name. */
suspend fun loadInstalledApps(context: Context): List<InstalledApp> = withContext(Dispatchers.IO) {
    val packages = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packages.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
        .map {
            InstalledApp(
                it.packageName, it.uid, it.loadLabel(packages).toString(), it.loadIcon(packages),
                emptyList(),
            )
        }
    val byUid = apps.groupBy { it.uid }
    apps.map { app ->
        app.copy(sharesUidWith = byUid.getValue(app.uid).filter { it !== app }.map { it.label })
    }.sortedBy { it.label.lowercase() }
}
