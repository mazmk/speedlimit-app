package com.mazmk.speedbreaker.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.Bytes
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.core.Theme
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.Flow

/** The only row holds everything in the configuration except the rules for single apps. */
@Entity(tableName = "settings")
internal data class SettingsRow(
    @PrimaryKey val id: Int = 1,
    val enabled: Boolean,
    val globalDown: Long?,
    val globalUp: Long?,
    val includeLocalNetwork: Boolean,
    val unit: SpeedUnit,
    val measureAllApps: Boolean,
    val startAfterRestart: Boolean,
    val theme: Theme,
    val createdAt: Long,
    val modifiedAt: Long,
)

@Entity(tableName = "app_rules")
internal data class AppRuleRow(
    @PrimaryKey val packageName: String,
    val mode: AppMode,
    val down: Long?,
    val up: Long?,
    val createdAt: Long,
    val modifiedAt: Long,
)

/** Data used by one app in one hour. Never holds addresses or names of servers. */
@Entity(tableName = "usage", primaryKeys = ["hour", "app"])
internal data class UsageRow(
    /** Hours since 1970, in UTC. */
    val hour: Long,
    /** A package name, or one of the special names in [UsageStore]. */
    val app: String,
    val down: Long,
    val up: Long,
)

data class AppUsage(val app: String, val down: Long, val up: Long)
data class HourUsage(val hour: Long, val down: Long, val up: Long)

@Dao
internal interface ConfigDao {
    @Query("SELECT * FROM settings WHERE id = 1")
    fun settings(): SettingsRow?

    @Query("SELECT * FROM app_rules")
    fun rules(): List<AppRuleRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun save(settings: SettingsRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun save(rules: List<AppRuleRow>)

    @Query("DELETE FROM app_rules WHERE packageName = :packageName")
    fun deleteRule(packageName: String)

    @Transaction
    fun replace(settings: SettingsRow, changedRules: List<AppRuleRow>, removedRules: Set<String>) {
        save(settings)
        save(changedRules)
        removedRules.forEach(::deleteRule)
    }
}

@Dao
internal interface UsageDao {
    @Query("UPDATE usage SET down = down + :down, up = up + :up WHERE hour = :hour AND app = :app")
    fun addToExisting(hour: Long, app: String, down: Long, up: Long): Int

    @Insert
    fun insert(row: UsageRow)

    @Query("DELETE FROM usage WHERE hour < :hour")
    fun deleteBefore(hour: Long)

    @Query("DELETE FROM usage")
    fun clear()

    @Query(
        "SELECT app, SUM(down) AS down, SUM(up) AS up FROM usage WHERE hour >= :from " +
            "GROUP BY app ORDER BY SUM(down) + SUM(up) DESC",
    )
    fun byApp(from: Long): Flow<List<AppUsage>>

    @Query(
        "SELECT hour, SUM(down) AS down, SUM(up) AS up FROM usage WHERE hour >= :from " +
            "GROUP BY hour ORDER BY hour",
    )
    fun byHour(from: Long): Flow<List<HourUsage>>

    // Android 10's SQLite has no "ON CONFLICT DO UPDATE".
    @Transaction
    fun add(hour: Long, amounts: Map<String, Bytes>, keepFrom: Long) {
        for ((app, bytes) in amounts) {
            if (addToExisting(hour, app, bytes.down, bytes.up) == 0) {
                insert(UsageRow(hour, app, bytes.down, bytes.up))
            }
        }
        deleteBefore(keepFrom)
    }
}

@Database(entities = [SettingsRow::class, AppRuleRow::class, UsageRow::class], version = 1)
internal abstract class SpeedBreakerDatabase : RoomDatabase() {
    abstract fun config(): ConfigDao
    abstract fun usage(): UsageDao

    companion object {
        /** All writes, in order. */
        val writer: ExecutorService = Executors.newSingleThreadExecutor()

        @Volatile
        private var instance: SpeedBreakerDatabase? = null

        fun get(context: Context): SpeedBreakerDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, SpeedBreakerDatabase::class.java, "speedbreaker.db",
            ).build().also { instance = it }
        }
    }
}
