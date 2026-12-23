package com.mazmk.speedbreaker.data

import android.content.Context
import android.util.Log
import com.mazmk.speedbreaker.core.Bytes
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.flow.Flow

/** How much data apps used through the limiter, by the hour. Kept for [DAYS] days on this phone. */
class UsageStore internal constructor(
    private val dao: UsageDao,
    private val writer: ExecutorService,
) {
    /** Totals since the given hour, biggest first. */
    fun byApp(fromHour: Long): Flow<List<AppUsage>> = dao.byApp(fromHour)

    fun byHour(fromHour: Long): Flow<List<HourUsage>> = dao.byHour(fromHour)

    fun add(amounts: Map<String, Bytes>, atMillis: Long = System.currentTimeMillis()) {
        if (amounts.isEmpty()) return
        val hour = hourOf(atMillis)
        write { dao.add(hour, amounts, keepFrom = hour - DAYS * 24) }
    }

    fun clear() = write { dao.clear() }

    private fun write(action: () -> Unit) = writer.execute {
        try {
            action()
        } catch (e: Exception) {
            Log.e("SpeedBreaker", "Couldn't save the usage history", e)
        }
    }

    companion object {
        const val DAYS = 31L

        /** Traffic that couldn't be matched to an app. */
        const val UNIDENTIFIED = "unidentified"

        /** Parts of Android that aren't packages. */
        const val SYSTEM = "system"

        fun hourOf(millis: Long): Long = Math.floorDiv(millis, 3_600_000L)

        fun get(context: Context) =
            UsageStore(SpeedBreakerDatabase.get(context).usage(), SpeedBreakerDatabase.writer)
    }
}
