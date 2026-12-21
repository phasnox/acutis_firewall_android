package com.acutis.firewall.data.db

import androidx.room.*
import com.acutis.firewall.data.db.entities.AppBlockRule
import kotlinx.coroutines.flow.Flow

@Dao
interface AppBlockRuleDao {
    @Query("SELECT * FROM app_block_rules ORDER BY id ASC")
    fun getAllRules(): Flow<List<AppBlockRule>>

    @Query("SELECT * FROM app_block_rules ORDER BY id ASC")
    suspend fun getAllRulesList(): List<AppBlockRule>

    @Query("SELECT * FROM app_block_rules WHERE isEnabled = 1 ORDER BY id ASC")
    suspend fun getEnabledRulesList(): List<AppBlockRule>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rule: AppBlockRule): Long

    @Update
    suspend fun update(rule: AppBlockRule)

    @Delete
    suspend fun delete(rule: AppBlockRule)

    @Query("DELETE FROM app_block_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE app_block_rules SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)
}
