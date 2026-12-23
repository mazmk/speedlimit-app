package com.mazmk.speedbreaker.data

import android.content.Context
import androidx.core.content.edit
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Bytes
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.core.Theme
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database =
        Room.inMemoryDatabaseBuilder(context, SpeedBreakerDatabase::class.java).build()
    private val writer = Executors.newSingleThreadExecutor()
    private val preferences = context.getSharedPreferences("test", Context.MODE_PRIVATE)

    private fun openStore() = ConfigStore(database.config(), writer, preferences)
    private fun waitForWrites() = writer.submit {}.get(10, TimeUnit.SECONDS)
    private fun <T> read(query: () -> T): T = writer.submit(query).get(10, TimeUnit.SECONDS)

    @AfterTest
    fun close() {
        writer.shutdown()
        database.close()
    }

    private val full = Config(
        enabled = true,
        globalDown = 512_000,
        apps = mapOf(
            "a" to AppRule(AppMode.LIMITED, 64_000, null),
            "b" to AppRule(AppMode.BLOCKED, null, 8_000),
        ),
        includeLocalNetwork = true,
        unit = SpeedUnit.BITS,
        measureAllApps = true,
        startAfterRestart = false,
        theme = Theme.DARK,
    )

    @Test
    fun startsWithDefaults() = assertEquals(Config(), openStore().config.value)

    @Test
    fun everythingSurvivesARestart() {
        openStore().update { full }
        assertEquals(full, openStore().config.value)
    }

    @Test
    fun removedRulesStayRemoved() {
        val store = openStore()
        store.update { full }
        store.update { it.copy(apps = it.apps - "a") }
        assertEquals(full.copy(apps = full.apps - "a"), openStore().config.value)
    }

    @Test
    fun keepsWhenARuleWasCreated() {
        val store = openStore()
        store.update { full }
        val created = read { database.config().rules() }.first { it.packageName == "a" }.createdAt
        Thread.sleep(5)
        openStore().update { it.copy(apps = it.apps + ("a" to AppRule(AppMode.BLOCKED))) }
        val row = read { database.config().rules() }.first { it.packageName == "a" }
        assertEquals(created, row.createdAt)
        assert(row.modifiedAt > created)
    }

    @Test
    fun takesOverTheConfigurationOfVersion01() {
        val old = """{"version":1,"enabled":true,"globalDown":128000,"globalUp":null,
            "apps":{"a":{"mode":"BLOCKED","down":null,"up":null}},
            "includeLocalNetwork":true,"unit":"BITS"}"""
        preferences.edit { putString("config", old) }
        val expected = Config(
            enabled = true,
            globalDown = 128_000,
            apps = mapOf("a" to AppRule(AppMode.BLOCKED)),
            includeLocalNetwork = true,
            unit = SpeedUnit.BITS,
        )
        assertEquals(expected, openStore().config.value)
        assertNull(preferences.getString("config", null))
        assertEquals(expected, openStore().config.value)
    }

    @Test
    fun aBrokenOldConfigurationDoesNotStopTheApp() {
        preferences.edit { putString("config", "{broken") }
        assertEquals(Config(), openStore().config.value)
    }

    @Test
    fun usageAddsUpAndOldHoursGoAway() = runBlocking {
        val usage = UsageStore(database.usage(), writer)
        val hour = 3_600_000L
        val now = 1_000_000 * hour
        usage.add(mapOf("a" to Bytes(1, 1)), now - (UsageStore.DAYS * 24 + 1) * hour)
        usage.add(mapOf("a" to Bytes(100, 10)), now - hour)
        usage.add(mapOf("a" to Bytes(100, 10), "b" to Bytes(500, 0)), now)
        usage.add(mapOf("a" to Bytes(50, 5)), now + 1)
        waitForWrites()
        assertEquals(
            listOf(AppUsage("b", 500, 0), AppUsage("a", 250, 25)), usage.byApp(0).first(),
        )
        assertEquals(
            listOf(HourUsage(999_999, 100, 10), HourUsage(1_000_000, 650, 15)),
            usage.byHour(0).first(),
        )
        assertEquals(1, usage.byHour(1_000_000).first().size)
        usage.clear()
        waitForWrites()
        assertEquals(emptyList(), usage.byApp(0).first())
    }
}
