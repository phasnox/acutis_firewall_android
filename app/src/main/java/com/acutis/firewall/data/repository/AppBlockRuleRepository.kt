package com.acutis.firewall.data.repository

import com.acutis.firewall.data.db.AppBlockRuleDao
import com.acutis.firewall.data.db.entities.AppBlockRule
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppBlockRuleRepository @Inject constructor(
    private val appBlockRuleDao: AppBlockRuleDao
) {
    fun getAllRules(): Flow<List<AppBlockRule>> = appBlockRuleDao.getAllRules()

    suspend fun getAllRulesList(): List<AppBlockRule> = appBlockRuleDao.getAllRulesList()

    suspend fun getEnabledRulesList(): List<AppBlockRule> = appBlockRuleDao.getEnabledRulesList()

    suspend fun addRule(rule: AppBlockRule): Long {
        validate(rule)
        return appBlockRuleDao.insert(rule)
    }

    suspend fun updateRule(rule: AppBlockRule) {
        validate(rule)
        appBlockRuleDao.update(rule)
    }

    suspend fun deleteRule(rule: AppBlockRule) = appBlockRuleDao.delete(rule)

    suspend fun deleteRuleById(id: Long) = appBlockRuleDao.deleteById(id)

    suspend fun setRuleEnabled(id: Long, enabled: Boolean) = appBlockRuleDao.setEnabled(id, enabled)

    fun createScheduleRule(
        packageName: String,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        daysOfWeek: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)
    ): AppBlockRule {
        require(packageName.isNotBlank()) { "Package name must not be blank" }
        val days = daysOfWeek.joinToString(",")
        validateSchedule(startHour, startMinute, endHour, endMinute, days)
        return AppBlockRule(
            packageName = packageName,
            startHour = startHour,
            startMinute = startMinute,
            endHour = endHour,
            endMinute = endMinute,
            daysOfWeek = days
        )
    }

    private fun validate(rule: AppBlockRule) {
        require(rule.packageName.isNotBlank()) { "Package name must not be blank" }
        validateSchedule(
            rule.startHour,
            rule.startMinute,
            rule.endHour,
            rule.endMinute,
            rule.daysOfWeek
        )
    }

    private fun validateSchedule(
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        daysOfWeek: String
    ) {
        require(startHour in 0..23) { "Start hour must be between 0 and 23" }
        require(endHour in 0..23) { "End hour must be between 0 and 23" }
        require(startMinute == 0 || startMinute == 30) { "Start minute must be 0 or 30" }
        require(endMinute == 0 || endMinute == 30) { "End minute must be 0 or 30" }
        require(startHour != endHour || startMinute != endMinute) {
            "Start and end times must differ"
        }
        require(daysOfWeek.isNotBlank()) { "At least one day is required" }
        require(
            daysOfWeek.split(",").all { day ->
                val dayNumber = day.trim().toIntOrNull()
                dayNumber != null && dayNumber in 1..7
            }
        ) {
            "Days must be ISO day numbers between 1 and 7"
        }
    }
}
