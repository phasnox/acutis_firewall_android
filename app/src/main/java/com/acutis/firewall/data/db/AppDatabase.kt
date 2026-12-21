package com.acutis.firewall.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.data.db.entities.BlockedSite
import com.acutis.firewall.data.db.entities.CustomBlocklist
import com.acutis.firewall.data.db.entities.TimeRule

@Database(
    entities = [BlockedSite::class, TimeRule::class, CustomBlocklist::class, AppBlockRule::class],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun blockedSiteDao(): BlockedSiteDao
    abstract fun timeRuleDao(): TimeRuleDao
    abstract fun customBlocklistDao(): CustomBlocklistDao
    abstract fun appBlockRuleDao(): AppBlockRuleDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE time_rules ADD COLUMN lastQueryTimestamp INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create custom_blocklists table
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS custom_blocklists (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        description TEXT NOT NULL DEFAULT '',
                        isEnabled INTEGER NOT NULL DEFAULT 1,
                        createdAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())

                // Add customListId column to blocked_sites
                database.execSQL("ALTER TABLE blocked_sites ADD COLUMN customListId INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add customListId column to time_rules
                database.execSQL("ALTER TABLE time_rules ADD COLUMN customListId INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS app_block_rules (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        packageName TEXT NOT NULL,
                        startHour INTEGER NOT NULL,
                        startMinute INTEGER NOT NULL,
                        endHour INTEGER NOT NULL,
                        endMinute INTEGER NOT NULL,
                        daysOfWeek TEXT NOT NULL,
                        isEnabled INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }
    }
}
