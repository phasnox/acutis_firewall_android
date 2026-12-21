package com.acutis.firewall.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.acutis.firewall.data.db.entities.AppBlockRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppBlockMigrationTest {
    private lateinit var context: Context
    private var databaseName: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        databaseName?.let { context.deleteDatabase(it) }
    }

    @Test
    fun migration4To5_preservesOldDataAndSupportsAppBlockRules() = runBlocking {
        val name = "app_block_migration_test_${System.nanoTime()}.db"
        databaseName = name

        // Let Room create the full v5 schema, then downgrade the file to a v4-shaped database.
        val initial = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        try {
            assertTrue(initial.appBlockRuleDao().getAllRulesList().isEmpty())
        } finally {
            initial.close()
        }

        val sqlite = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            sqlite.execSQL("DROP TABLE IF EXISTS app_block_rules")
            sqlite.execSQL("DELETE FROM room_master_table")
            sqlite.execSQL(
                "INSERT INTO custom_blocklists (id, name, description, isEnabled, createdAt) " +
                    "VALUES (7, 'Legacy list', 'Version 4 row', 1, 1234)"
            )
            sqlite.version = 4
        } finally {
            sqlite.close()
        }

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()
        try {
            // Opening through Room validates the migrated schema against the v5 entities.
            val legacy = migrated.customBlocklistDao().getAllLists().first().single()
            assertEquals(7L, legacy.id)
            assertEquals("Legacy list", legacy.name)
            assertEquals("Version 4 row", legacy.description)
            assertTrue(legacy.isEnabled)
            assertEquals(1234L, legacy.createdAt)

            val dao = migrated.appBlockRuleDao()
            assertTrue(dao.getAllRulesList().isEmpty())

            // Duplicate packages are allowed; ids remain stable and ordered.
            val firstId = dao.insert(
                AppBlockRule(
                    packageName = "com.example.child",
                    startHour = 8,
                    startMinute = 30,
                    endHour = 15,
                    endMinute = 0,
                    daysOfWeek = "1,2,3,4,5",
                    isEnabled = true
                )
            )
            val secondId = dao.insert(
                AppBlockRule(
                    packageName = "com.example.child",
                    startHour = 20,
                    startMinute = 0,
                    endHour = 22,
                    endMinute = 30
                )
            )
            assertTrue(firstId > 0)
            assertTrue(secondId > firstId)

            val all = dao.getAllRulesList()
            assertEquals(listOf(firstId, secondId), all.map { it.id })
            assertEquals("1,2,3,4,5", all[0].daysOfWeek)
            assertEquals("1,2,3,4,5,6,7", all[1].daysOfWeek)

            dao.setEnabled(secondId, false)
            assertEquals(listOf(firstId), dao.getEnabledRulesList().map { it.id })

            val updated = all[0].copy(endHour = 16, endMinute = 30, daysOfWeek = "1,2,3,4,5,6,7")
            dao.update(updated)
            assertEquals(updated, dao.getAllRulesList().first())

            dao.deleteById(secondId)
            assertEquals(listOf(firstId), dao.getAllRulesList().map { it.id })

            dao.delete(updated)
            assertTrue(dao.getAllRulesList().isEmpty())
        } finally {
            migrated.close()
        }
    }
}
