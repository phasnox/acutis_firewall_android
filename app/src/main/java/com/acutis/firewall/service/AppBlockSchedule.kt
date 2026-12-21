package com.acutis.firewall.service

import com.acutis.firewall.data.db.entities.AppBlockRule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Pure schedule evaluation for app blocking windows.
 *
 * A window is the half-open local interval [start, end). Overnight windows
 * (start after end) belong to the ISO day on which they start and end on the
 * following local date. Boundaries resolve through [LocalDate.atTime] and
 * [atZone], so DST gaps shift forward and overlaps choose the earlier offset.
 * Windows whose resolved end is not after their start are ignored.
 */
object AppBlockSchedule {

    private const val LOOKAHEAD_DAYS = 7L

    fun blockedPackages(
        rules: List<AppBlockRule>,
        now: ZonedDateTime = ZonedDateTime.now()
    ): Set<String> {
        if (rules.isEmpty()) return emptySet()

        val zone = now.zone
        val nowInstant = now.toInstant()
        val dates = lookaroundDates(now.toLocalDate())
        val blocked = mutableSetOf<String>()

        for (rule in rules) {
            if (!rule.isEnabled || rule.packageName in blocked) continue
            val days = parseDays(rule.daysOfWeek)
            if (days.isEmpty()) continue

            for (date in dates) {
                if (date.dayOfWeek.value !in days) continue
                val window = resolveWindow(rule, date, zone) ?: continue
                if (window.contains(nowInstant)) {
                    blocked += rule.packageName
                    break
                }
            }
        }
        return blocked
    }

    fun nextTransition(
        rules: List<AppBlockRule>,
        now: ZonedDateTime = ZonedDateTime.now()
    ): ZonedDateTime? {
        if (rules.isEmpty()) return null

        val zone = now.zone
        val nowInstant = now.toInstant()
        val dates = lookaroundDates(now.toLocalDate())
        var earliest: ZonedDateTime? = null
        var earliestInstant: Instant? = null

        for (rule in rules) {
            if (!rule.isEnabled) continue
            val days = parseDays(rule.daysOfWeek)
            if (days.isEmpty()) continue

            for (date in dates) {
                if (date.dayOfWeek.value !in days) continue
                val window = resolveWindow(rule, date, zone) ?: continue

                val startInstant = window.start.toInstant()
                val currentAtStart = earliestInstant
                if (startInstant.isAfter(nowInstant) &&
                    (currentAtStart == null || startInstant.isBefore(currentAtStart))
                ) {
                    earliest = window.start
                    earliestInstant = startInstant
                }

                val endInstant = window.end.toInstant()
                val currentAtEnd = earliestInstant
                if (endInstant.isAfter(nowInstant) &&
                    (currentAtEnd == null || endInstant.isBefore(currentAtEnd))
                ) {
                    earliest = window.end
                    earliestInstant = endInstant
                }
            }
        }
        return earliest
    }

    private fun resolveWindow(
        rule: AppBlockRule,
        date: LocalDate,
        zone: ZoneId
    ): Window? {
        val startTotal = rule.startHour * 60 + rule.startMinute
        val endTotal = rule.endHour * 60 + rule.endMinute
        if (startTotal == endTotal) return null

        val start = date.atTime(rule.startHour, rule.startMinute).atZone(zone)
        val endDate = if (startTotal < endTotal) date else date.plusDays(1)
        val end = endDate.atTime(rule.endHour, rule.endMinute).atZone(zone)
        if (!start.toInstant().isBefore(end.toInstant())) return null
        return Window(start, end)
    }

    private fun lookaroundDates(today: LocalDate): List<LocalDate> =
        (-1L..LOOKAHEAD_DAYS).map { offset -> today.plusDays(offset) }

    private fun parseDays(daysOfWeek: String): Set<Int> {
        if (daysOfWeek.isBlank()) return emptySet()
        return daysOfWeek.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filterTo(mutableSetOf()) { it in 1..7 }
    }

    private data class Window(
        val start: ZonedDateTime,
        val end: ZonedDateTime
    ) {
        fun contains(instant: Instant): Boolean =
            !instant.isBefore(start.toInstant()) && instant.isBefore(end.toInstant())
    }
}
