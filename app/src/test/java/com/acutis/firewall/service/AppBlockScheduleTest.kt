package com.acutis.firewall.service

import com.acutis.firewall.data.db.entities.AppBlockRule
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AppBlockScheduleTest {

    private val utc: ZoneId = ZoneId.of("UTC")
    private val newYork: ZoneId = ZoneId.of("America/New_York")

    private fun rule(
        packageName: String = "com.example.app",
        startHour: Int = 9,
        startMinute: Int = 0,
        endHour: Int = 17,
        endMinute: Int = 0,
        daysOfWeek: String = "1,2,3,4,5,6,7",
        isEnabled: Boolean = true,
        id: Long = 0
    ) = AppBlockRule(
        id = id,
        packageName = packageName,
        startHour = startHour,
        startMinute = startMinute,
        endHour = endHour,
        endMinute = endMinute,
        daysOfWeek = daysOfWeek,
        isEnabled = isEnabled
    )

    private fun at(
        year: Int = 2026,
        month: Int = 3,
        day: Int = 2,
        hour: Int = 0,
        minute: Int = 0,
        second: Int = 0,
        zone: ZoneId = utc
    ): ZonedDateTime = ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone)

    @Test
    fun `same-day window is blocked at start and unblocked at end`() {
        val rule = rule(
            startHour = 9,
            startMinute = 0,
            endHour = 17,
            endMinute = 0,
            daysOfWeek = "1"
        )
        // Monday 2026-03-02
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 2, hour = 8, minute = 59, second = 59))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 2, hour = 9))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 2, hour = 16, minute = 59, second = 59))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 2, hour = 17))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 2, hour = 17, minute = 0, second = 1))).isEmpty()
    }

    @Test
    fun `nextTransition finds earliest boundary strictly after now`() {
        val rule = rule(startHour = 9, endHour = 17, daysOfWeek = "1")
        // Monday 2026-03-02
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 2, hour = 8)))
            .isEqualTo(at(day = 2, hour = 9))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 2, hour = 9)))
            .isEqualTo(at(day = 2, hour = 17))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 2, hour = 16, minute = 59, second = 59)))
            .isEqualTo(at(day = 2, hour = 17))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 2, hour = 17)))
            .isEqualTo(at(day = 9, hour = 9))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 2, hour = 18)))
            .isEqualTo(at(day = 9, hour = 9))
    }

    @Test
    fun `overnight Friday window blocks into Saturday and unblocks at end`() {
        val rule = rule(
            startHour = 22,
            startMinute = 0,
            endHour = 6,
            endMinute = 0,
            daysOfWeek = "5"
        )
        // Friday 2026-03-06 into Saturday 2026-03-07
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 6, hour = 21, minute = 59, second = 59))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 6, hour = 22))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 7, hour = 1))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 7, hour = 5, minute = 59, second = 59))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 7, hour = 6))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 7, hour = 22))).isEmpty()
    }

    @Test
    fun `overnight nextTransition after midnight returns end then next start`() {
        val rule = rule(
            startHour = 22,
            startMinute = 0,
            endHour = 6,
            endMinute = 0,
            daysOfWeek = "5"
        )
        // Friday 2026-03-06 into Saturday 2026-03-07
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 6, hour = 23)))
            .isEqualTo(at(day = 7, hour = 6))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 7, hour = 0, minute = 30)))
            .isEqualTo(at(day = 7, hour = 6))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 7, hour = 5, minute = 59, second = 59)))
            .isEqualTo(at(day = 7, hour = 6))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 7, hour = 6)))
            .isEqualTo(at(day = 13, hour = 22))
    }

    @Test
    fun `Sunday overnight wraps into Monday and schedules next week`() {
        val rule = rule(
            startHour = 22,
            startMinute = 0,
            endHour = 6,
            endMinute = 0,
            daysOfWeek = "7"
        )
        // Sunday 2026-03-08 into Monday 2026-03-09
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 8, hour = 23))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 9, hour = 1))).containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(rule), at(day = 9, hour = 6))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 9, hour = 1)))
            .isEqualTo(at(day = 9, hour = 6))
        assertThat(AppBlockSchedule.nextTransition(listOf(rule), at(day = 9, hour = 6)))
            .isEqualTo(at(day = 15, hour = 22))
    }

    @Test
    fun `empty rules produce no blocks or transition`() {
        val now = at(day = 2, hour = 10)
        assertThat(AppBlockSchedule.blockedPackages(emptyList(), now)).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(emptyList(), now)).isNull()
    }

    @Test
    fun `disabled and empty-day rules are ignored`() {
        val disabled = rule(packageName = "com.example.disabled", isEnabled = false)
        val emptyDays = rule(packageName = "com.example.empty", daysOfWeek = "")
        val enabled = rule(packageName = "com.example.enabled", isEnabled = true)
        val now = at(day = 2, hour = 10)

        assertThat(AppBlockSchedule.blockedPackages(listOf(disabled, emptyDays), now)).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(disabled, emptyDays), now)).isNull()
        assertThat(AppBlockSchedule.blockedPackages(listOf(disabled, emptyDays, enabled), now))
            .containsExactly("com.example.enabled")
        assertThat(AppBlockSchedule.nextTransition(listOf(disabled, emptyDays, enabled), now))
            .isEqualTo(at(day = 2, hour = 17))
    }

    @Test
    fun `overlapping rules union blocks and nextTransition tracks earliest boundary`() {
        val morning = rule(
            packageName = "com.example.app",
            startHour = 9,
            startMinute = 0,
            endHour = 12,
            endMinute = 0
        )
        val afternoon = rule(
            packageName = "com.example.app",
            startHour = 11,
            startMinute = 0,
            endHour = 14,
            endMinute = 0
        )
        // Monday 2026-03-02
        assertThat(AppBlockSchedule.blockedPackages(listOf(morning, afternoon), at(day = 2, hour = 9)))
            .containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(morning, afternoon), at(day = 2, hour = 11, minute = 30)))
            .containsExactly("com.example.app")
        assertThat(AppBlockSchedule.blockedPackages(listOf(morning, afternoon), at(day = 2, hour = 14)))
            .isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(morning, afternoon), at(day = 2, hour = 10)))
            .isEqualTo(at(day = 2, hour = 11))
        assertThat(AppBlockSchedule.nextTransition(listOf(morning, afternoon), at(day = 2, hour = 11)))
            .isEqualTo(at(day = 2, hour = 12))
        assertThat(AppBlockSchedule.nextTransition(listOf(morning, afternoon), at(day = 2, hour = 13)))
            .isEqualTo(at(day = 2, hour = 14))
    }

    @Test
    fun `equal start and end is invalid and never blocks all day`() {
        val invalid = rule(
            packageName = "com.example.invalid",
            startHour = 9,
            startMinute = 0,
            endHour = 9,
            endMinute = 0
        )
        val midnight = rule(
            packageName = "com.example.midnight",
            startHour = 0,
            startMinute = 0,
            endHour = 0,
            endMinute = 0
        )

        assertThat(AppBlockSchedule.blockedPackages(listOf(invalid, midnight), at(day = 2, hour = 0))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(invalid, midnight), at(day = 2, hour = 9))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(invalid, midnight), at(day = 2, hour = 23, minute = 59, second = 59))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(invalid, midnight), at(day = 2, hour = 10))).isNull()
    }

    @Test
    fun `spring DST gap shifts boundaries for matching and nextTransition`() {
        // Sunday 2026-03-08: clocks jump from 02:00 EST to 03:00 EDT.
        val startsInGap = rule(
            packageName = "com.example.gapstart",
            startHour = 2,
            startMinute = 30,
            endHour = 4,
            endMinute = 0,
            daysOfWeek = "7"
        )
        assertThat(AppBlockSchedule.blockedPackages(listOf(startsInGap), at(day = 8, hour = 3, minute = 29, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(startsInGap), at(day = 8, hour = 3, minute = 30, zone = newYork)))
            .containsExactly("com.example.gapstart")
        assertThat(AppBlockSchedule.blockedPackages(listOf(startsInGap), at(day = 8, hour = 4, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(startsInGap), at(day = 8, hour = 1, zone = newYork)))
            .isEqualTo(at(day = 8, hour = 3, minute = 30, zone = newYork))
        assertThat(AppBlockSchedule.nextTransition(listOf(startsInGap), at(day = 8, hour = 3, minute = 30, zone = newYork)))
            .isEqualTo(at(day = 8, hour = 4, zone = newYork))

        val endsInGap = rule(
            packageName = "com.example.gapend",
            startHour = 1,
            startMinute = 30,
            endHour = 2,
            endMinute = 30,
            daysOfWeek = "7"
        )
        assertThat(AppBlockSchedule.blockedPackages(listOf(endsInGap), at(day = 8, hour = 3, minute = 15, zone = newYork)))
            .containsExactly("com.example.gapend")
        assertThat(AppBlockSchedule.blockedPackages(listOf(endsInGap), at(day = 8, hour = 3, minute = 30, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(endsInGap), at(day = 8, hour = 1, minute = 45, zone = newYork)))
            .isEqualTo(at(day = 8, hour = 3, minute = 30, zone = newYork))

        val omitted = rule(
            packageName = "com.example.omitted",
            startHour = 2,
            startMinute = 30,
            endHour = 3,
            endMinute = 15,
            daysOfWeek = "7"
        )
        assertThat(AppBlockSchedule.blockedPackages(listOf(omitted), at(day = 8, hour = 3, minute = 20, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(omitted), at(day = 8, hour = 3, minute = 20, zone = newYork)))
            .isEqualTo(at(day = 15, hour = 2, minute = 30, zone = newYork))
    }

    @Test
    fun `fall DST overlap resolves earlier offset for matching and nextTransition`() {
        // Sunday 2026-11-01: clocks repeat 01:00-01:59, first EDT then EST.
        val spanning = rule(
            packageName = "com.example.spanning",
            startHour = 1,
            startMinute = 0,
            endHour = 2,
            endMinute = 0,
            daysOfWeek = "7"
        )
        val earlierOneThirty = at(month = 11, day = 1, hour = 1, minute = 30, zone = newYork)
        val laterOneThirty = earlierOneThirty.withLaterOffsetAtOverlap()

        assertThat(AppBlockSchedule.blockedPackages(listOf(spanning), at(month = 11, day = 1, hour = 0, minute = 59, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.blockedPackages(listOf(spanning), at(month = 11, day = 1, hour = 1, zone = newYork)))
            .containsExactly("com.example.spanning")
        assertThat(AppBlockSchedule.blockedPackages(listOf(spanning), earlierOneThirty))
            .containsExactly("com.example.spanning")
        assertThat(AppBlockSchedule.blockedPackages(listOf(spanning), laterOneThirty))
            .containsExactly("com.example.spanning")
        assertThat(AppBlockSchedule.blockedPackages(listOf(spanning), at(month = 11, day = 1, hour = 2, zone = newYork))).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(spanning), at(month = 11, day = 1, hour = 0, minute = 30, zone = newYork)))
            .isEqualTo(at(month = 11, day = 1, hour = 1, zone = newYork))
        assertThat(AppBlockSchedule.nextTransition(listOf(spanning), at(month = 11, day = 1, hour = 1, zone = newYork)))
            .isEqualTo(at(month = 11, day = 1, hour = 2, zone = newYork))
        assertThat(AppBlockSchedule.nextTransition(listOf(spanning), laterOneThirty))
            .isEqualTo(at(month = 11, day = 1, hour = 2, zone = newYork))

        val narrow = rule(
            packageName = "com.example.narrow",
            startHour = 1,
            startMinute = 30,
            endHour = 1,
            endMinute = 45,
            daysOfWeek = "7"
        )
        val earlierOneForty = at(month = 11, day = 1, hour = 1, minute = 40, zone = newYork)
        val laterOneForty = earlierOneForty.withLaterOffsetAtOverlap()

        assertThat(AppBlockSchedule.blockedPackages(listOf(narrow), earlierOneForty))
            .containsExactly("com.example.narrow")
        assertThat(AppBlockSchedule.blockedPackages(listOf(narrow), laterOneForty)).isEmpty()
        assertThat(AppBlockSchedule.nextTransition(listOf(narrow), at(month = 11, day = 1, hour = 1, zone = newYork)))
            .isEqualTo(at(month = 11, day = 1, hour = 1, minute = 30, zone = newYork))
        assertThat(AppBlockSchedule.nextTransition(listOf(narrow), at(month = 11, day = 1, hour = 1, minute = 30, zone = newYork)))
            .isEqualTo(at(month = 11, day = 1, hour = 1, minute = 45, zone = newYork))
        assertThat(AppBlockSchedule.nextTransition(listOf(narrow), laterOneForty))
            .isEqualTo(at(month = 11, day = 8, hour = 1, minute = 30, zone = newYork))
    }
}
