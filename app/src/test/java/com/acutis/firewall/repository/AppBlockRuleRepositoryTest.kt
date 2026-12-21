package com.acutis.firewall.repository

import com.acutis.firewall.data.db.AppBlockRuleDao
import com.acutis.firewall.data.db.entities.AppBlockRule
import com.acutis.firewall.data.repository.AppBlockRuleRepository
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class AppBlockRuleRepositoryTest {

    private lateinit var appBlockRuleDao: AppBlockRuleDao
    private lateinit var repository: AppBlockRuleRepository

    @Before
    fun setup() {
        appBlockRuleDao = mockk(relaxed = true)
        repository = AppBlockRuleRepository(appBlockRuleDao)
    }

    private fun validRule(
        id: Long = 1,
        packageName: String = "com.example.app",
        isEnabled: Boolean = true
    ) = AppBlockRule(
        id = id,
        packageName = packageName,
        startHour = 8,
        startMinute = 0,
        endHour = 17,
        endMinute = 30,
        isEnabled = isEnabled
    )

    @Test
    fun `createScheduleRule creates rule with correct defaults`() {
        // When
        val rule = repository.createScheduleRule(
            packageName = "com.example.app",
            startHour = 8,
            startMinute = 30,
            endHour = 17,
            endMinute = 0
        )

        // Then
        assertThat(rule.id).isEqualTo(0L)
        assertThat(rule.packageName).isEqualTo("com.example.app")
        assertThat(rule.startHour).isEqualTo(8)
        assertThat(rule.startMinute).isEqualTo(30)
        assertThat(rule.endHour).isEqualTo(17)
        assertThat(rule.endMinute).isEqualTo(0)
        assertThat(rule.daysOfWeek).isEqualTo("1,2,3,4,5,6,7")
        assertThat(rule.isEnabled).isTrue()
    }

    @Test
    fun `createScheduleRule supports non-default days and overnight window`() {
        // When
        val rule = repository.createScheduleRule(
            packageName = "com.example.game",
            startHour = 22,
            startMinute = 0,
            endHour = 6,
            endMinute = 30,
            daysOfWeek = listOf(5, 6)
        )

        // Then
        assertThat(rule.packageName).isEqualTo("com.example.game")
        assertThat(rule.startHour).isEqualTo(22)
        assertThat(rule.startMinute).isEqualTo(0)
        assertThat(rule.endHour).isEqualTo(6)
        assertThat(rule.endMinute).isEqualTo(30)
        assertThat(rule.daysOfWeek).isEqualTo("5,6")
    }

    @Test
    fun `createScheduleRule rejects invalid input`() {
        val invalidCases: List<() -> Unit> = listOf(
            { repository.createScheduleRule("", 8, 0, 17, 0) },
            { repository.createScheduleRule("   ", 8, 0, 17, 0) },
            { repository.createScheduleRule("com.example.app", 8, 0, 17, 0, emptyList()) },
            { repository.createScheduleRule("com.example.app", 8, 0, 17, 0, listOf(0)) },
            { repository.createScheduleRule("com.example.app", 8, 0, 17, 0, listOf(8)) },
            { repository.createScheduleRule("com.example.app", -1, 0, 17, 0) },
            { repository.createScheduleRule("com.example.app", 24, 0, 17, 0) },
            { repository.createScheduleRule("com.example.app", 8, 0, -1, 0) },
            { repository.createScheduleRule("com.example.app", 8, 0, 24, 0) },
            { repository.createScheduleRule("com.example.app", 8, 15, 17, 0) },
            { repository.createScheduleRule("com.example.app", 8, 0, 17, 45) },
            { repository.createScheduleRule("com.example.app", 8, 30, 8, 30) },
            { repository.createScheduleRule("com.example.app", 0, 0, 0, 0) }
        )

        invalidCases.forEach { case ->
            assertThrows(IllegalArgumentException::class.java) { case() }
        }
    }

    @Test
    fun `addRule calls dao insert and returns id`() = runTest {
        // Given
        val rule = validRule()
        coEvery { appBlockRuleDao.insert(any()) } returns 42L

        // When
        val id = repository.addRule(rule)

        // Then
        assertThat(id).isEqualTo(42L)
        coVerify { appBlockRuleDao.insert(rule) }
    }

    @Test
    fun `addRule accepts disabled rule and preserves its fields`() = runTest {
        // Given
        val rule = validRule(id = 7, isEnabled = false)
        coEvery { appBlockRuleDao.insert(any()) } returns 7L

        // When
        repository.addRule(rule)

        // Then
        coVerify { appBlockRuleDao.insert(rule) }
    }

    @Test
    fun `addRule rejects invalid rule without writing`() = runTest {
        // Given
        val rule = validRule().copy(daysOfWeek = "1,8")

        // When
        val error = runCatching { repository.addRule(rule) }.exceptionOrNull()

        // Then
        assertThat(error is IllegalArgumentException).isTrue()
        coVerify(exactly = 0) { appBlockRuleDao.insert(any()) }
    }

    @Test
    fun `updateRule calls dao update with original id`() = runTest {
        // Given
        val rule = validRule(id = 9, isEnabled = false)
        coEvery { appBlockRuleDao.update(any()) } just Runs

        // When
        repository.updateRule(rule)

        // Then
        coVerify { appBlockRuleDao.update(rule) }
    }

    @Test
    fun `updateRule rejects equal endpoints without writing`() = runTest {
        // Given
        val rule = validRule().copy(endHour = 8, endMinute = 0)

        // When
        val error = runCatching { repository.updateRule(rule) }.exceptionOrNull()

        // Then
        assertThat(error is IllegalArgumentException).isTrue()
        coVerify(exactly = 0) { appBlockRuleDao.update(any()) }
    }

    @Test
    fun `deleteRule calls dao delete`() = runTest {
        // Given
        val rule = validRule()

        // When
        repository.deleteRule(rule)

        // Then
        coVerify { appBlockRuleDao.delete(rule) }
    }

    @Test
    fun `deleteRuleById calls dao deleteById`() = runTest {
        // When
        repository.deleteRuleById(5L)

        // Then
        coVerify { appBlockRuleDao.deleteById(5L) }
    }

    @Test
    fun `setRuleEnabled calls dao setEnabled`() = runTest {
        // When
        repository.setRuleEnabled(3L, false)

        // Then
        coVerify { appBlockRuleDao.setEnabled(3L, false) }
    }

    @Test
    fun `getAllRules returns flow from dao`() = runTest {
        // Given
        val rules = listOf(validRule(id = 1), validRule(id = 2, isEnabled = false))
        every { appBlockRuleDao.getAllRules() } returns flowOf(rules)

        // When
        val flow = repository.getAllRules()

        // Then
        flow.collect { result ->
            assertThat(result).isEqualTo(rules)
        }
    }

    @Test
    fun `getAllRulesList returns rules from dao`() = runTest {
        // Given
        val rules = listOf(validRule(id = 1), validRule(id = 2, isEnabled = false))
        coEvery { appBlockRuleDao.getAllRulesList() } returns rules

        // When
        val result = repository.getAllRulesList()

        // Then
        assertThat(result).isEqualTo(rules)
    }

    @Test
    fun `getEnabledRulesList returns enabled rules from dao`() = runTest {
        // Given
        val rules = listOf(validRule(id = 1, isEnabled = true))
        coEvery { appBlockRuleDao.getEnabledRulesList() } returns rules

        // When
        val result = repository.getEnabledRulesList()

        // Then
        assertThat(result).isEqualTo(rules)
    }
}
