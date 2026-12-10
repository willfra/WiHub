package com.wihub.tv.catalog

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class ParsedReleaseDate(
    val year: Int,
    val month: Int? = null,
    val day: Int? = null
) {
    val isYearOnly: Boolean
        get() = month == null || day == null

    fun toLocalDate(): LocalDate? {
        val m = month ?: return null
        val d = day ?: return null
        return runCatching { LocalDate.of(year, m, d) }.getOrNull()
    }

    fun toIsoDate(): String {
        val ld = toLocalDate() ?: return ""
        return String.format("%04d-%02d-%02d", ld.year, ld.monthValue, ld.dayOfMonth)
    }
}

enum class TheatricalStatus {
    NONE,
    CAM_ONLY,
    NO_DIGITAL_YET
}

/**
 * Pure JVM utilities for movie/series/episode release lifecycle:
 * - Parsing exact ISO-8601 dates from Cinemeta / FenixFlix / IMDb GraphQL
 * - Classifying upcoming titles, countdown labels, and compact poster badges
 * - Detecting recent theatrical-only releases (CAM/TS only or pre-digital window)
 * - Detecting library items saved before release that have now premiered
 */
object ReleaseDateUtils {

    private val ISO_FULL_REGEX = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val ISO_YEAR_MONTH_REGEX = Regex("""^(\d{4})-(\d{1,2})$""")
    private val FIRST_YEAR_REGEX = Regex("""(19\d{2}|20\d{2})""")
    private val MONTH_SHORT_PT = arrayOf(
        "", "JAN", "FEV", "MAR", "ABR", "MAI", "JUN",
        "JUL", "AGO", "SET", "OUT", "NOV", "DEZ"
    )
    private val MONTH_LOWER_PT = arrayOf(
        "", "jan", "fev", "mar", "abr", "mai", "jun",
        "jul", "ago", "set", "out", "nov", "dez"
    )

    private const val THEATRICAL_CAM_WINDOW_DAYS = 120
    private const val THEATRICAL_NO_DIGITAL_WINDOW_DAYS = 45

    fun todayDate(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    fun parseReleaseDate(
        releasedAt: String,
        releaseInfo: String = ""
    ): ParsedReleaseDate? {
        val cleanIso = releasedAt.trim()
        if (cleanIso.isNotEmpty()) {
            ISO_FULL_REGEX.find(cleanIso)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val d = m.groupValues[3].toIntOrNull()
                if (y != null && mo != null && d != null &&
                    runCatching { LocalDate.of(y, mo, d) }.isSuccess
                ) {
                    return ParsedReleaseDate(y, mo, d)
                }
            }
            ISO_YEAR_MONTH_REGEX.find(cleanIso)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                if (y != null && mo != null && mo in 1..12) {
                    return ParsedReleaseDate(y, mo, null)
                }
            }
            FIRST_YEAR_REGEX.find(cleanIso)?.value?.toIntOrNull()?.let { y ->
                return ParsedReleaseDate(y, null, null)
            }
        }

        val cleanInfo = releaseInfo.trim()
        if (cleanInfo.isNotEmpty()) {
            // For series ranges like "2022–2027", the first year is the premiere year.
            FIRST_YEAR_REGEX.find(cleanInfo)?.value?.toIntOrNull()?.let { y ->
                return ParsedReleaseDate(y, null, null)
            }
        }
        return null
    }

    fun isUpcoming(
        releasedAt: String,
        releaseInfo: String = "",
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return false
        val today = todayDate(nowMs, zone)
        val full = parsed.toLocalDate()
        if (full != null) {
            return full.isAfter(today)
        }
        val month = parsed.month
        if (month != null) {
            return parsed.year > today.year || (parsed.year == today.year && month > today.monthValue)
        }
        return parsed.year > today.year
    }

    fun daysUntilRelease(
        releasedAt: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Int? {
        val full = parseReleaseDate(releasedAt)?.toLocalDate() ?: return null
        val today = todayDate(nowMs, zone)
        return ChronoUnit.DAYS.between(today, full).toInt()
    }

    fun daysSinceRelease(
        releasedAt: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Int? {
        val full = parseReleaseDate(releasedAt)?.toLocalDate() ?: return null
        val today = todayDate(nowMs, zone)
        val diff = ChronoUnit.DAYS.between(full, today).toInt()
        return if (diff >= 0) diff else null
    }

    /**
     * Compact label for 2:3 poster badges:
     * "AMANHÃ", "EM 9 DIAS", "18/12", "JAN 2027", "EM 2027", or "EM BREVE".
     */
    fun formatPosterBadge(
        releasedAt: String,
        releaseInfo: String = "",
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return "EM BREVE"
        val today = todayDate(nowMs, zone)
        val full = parsed.toLocalDate()
        if (full != null) {
            val days = ChronoUnit.DAYS.between(today, full).toInt()
            return when {
                days <= 0 -> "HOJE"
                days == 1 -> "AMANHÃ"
                days in 2..14 -> "EM $days DIAS"
                full.year == today.year -> String.format("%02d/%02d", full.dayOfMonth, full.monthValue)
                else -> "${MONTH_SHORT_PT[full.monthValue]} ${full.year}"
            }
        }
        val month = parsed.month
        if (month != null && month in 1..12) {
            return "${MONTH_SHORT_PT[month]} ${parsed.year}"
        }
        return if (parsed.year > today.year) "EM ${parsed.year}" else "EM BREVE"
    }

    fun formatShortDate(
        releasedAt: String,
        releaseInfo: String = ""
    ): String {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return ""
        val full = parsed.toLocalDate()
        if (full != null) {
            return String.format("%02d/%02d/%04d", full.dayOfMonth, full.monthValue, full.year)
        }
        val month = parsed.month
        if (month != null && month in 1..12) {
            return "${MONTH_LOWER_PT[month]}/${parsed.year}"
        }
        return parsed.year.toString()
    }

    fun formatCompactDate(
        releasedAt: String,
        releaseInfo: String = "",
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return "Em breve"
        val today = todayDate(nowMs, zone)
        val full = parsed.toLocalDate()
        if (full != null) {
            return if (full.year == today.year) {
                String.format("%02d/%02d", full.dayOfMonth, full.monthValue)
            } else {
                String.format("%02d/%02d/%04d", full.dayOfMonth, full.monthValue, full.year)
            }
        }
        val month = parsed.month
        if (month != null && month in 1..12) {
            return "${MONTH_LOWER_PT[month]}/${parsed.year}"
        }
        return parsed.year.toString()
    }

    /**
     * Rich PT-BR countdown string for Hero metadata and MediaDetailActivity.
     */
    fun formatDetailCountdown(
        releasedAt: String,
        releaseInfo: String = "",
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return "Em breve"
        val today = todayDate(nowMs, zone)
        val full = parsed.toLocalDate()
        if (full != null) {
            val days = ChronoUnit.DAYS.between(today, full).toInt()
            val formatted = String.format("%02d/%02d/%04d", full.dayOfMonth, full.monthValue, full.year)
            return when {
                days <= 0 -> "Estreia hoje ($formatted)"
                days == 1 -> "Estreia amanhã · $formatted"
                days in 2..60 -> "Estreia em $formatted · Faltam $days dias"
                else -> "Estreia em $formatted"
            }
        }
        val month = parsed.month
        if (month != null && month in 1..12) {
            return "Estreia prevista em ${MONTH_LOWER_PT[month]}/${parsed.year}"
        }
        return if (parsed.year > today.year) {
            "Estreia prevista para ${parsed.year}"
        } else {
            "Em breve"
        }
    }

    /**
     * Picks the richer release date between two metadata records (always prefers exact YYYY-MM-DD).
     */
    fun preferRicherDate(primary: String, secondary: String): String {
        val p = primary.trim()
        val s = secondary.trim()
        if (p.isEmpty()) return s
        if (s.isEmpty()) return p
        val pFull = parseReleaseDate(p)?.toLocalDate() != null
        val sFull = parseReleaseDate(s)?.toLocalDate() != null
        return when {
            pFull -> p
            sFull -> s
            else -> p
        }
    }

    /**
     * Detects whether a recently released movie is currently theatrical-only:
     * - [TheatricalStatus.CAM_ONLY]: only CAM/TS/TC streams exist so far.
     * - [TheatricalStatus.NO_DIGITAL_YET]: released in theaters within ~45 days and zero HTTP streams exist yet.
     */
    fun detectTheatricalStatus(
        item: MediaItemSummary,
        directStreams: List<ResolvedStream>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): TheatricalStatus {
        if (!item.type.equals("movie", ignoreCase = true)) return TheatricalStatus.NONE
        if (isUpcoming(item.releasedAt, item.releaseInfo, nowMs, zone)) return TheatricalStatus.NONE

        val today = todayDate(nowMs, zone)
        val daysSince = daysSinceRelease(item.releasedAt, nowMs, zone)
        val isRecentForCam = when {
            daysSince != null -> daysSince in 0..THEATRICAL_CAM_WINDOW_DAYS
            else -> item.releaseYearInt() == today.year
        }
        if (directStreams.isNotEmpty() && directStreams.all { it.isCam } && isRecentForCam) {
            return TheatricalStatus.CAM_ONLY
        }
        if (directStreams.isEmpty() && daysSince != null && daysSince in 0..THEATRICAL_NO_DIGITAL_WINDOW_DAYS) {
            return TheatricalStatus.NO_DIGITAL_YET
        }
        return TheatricalStatus.NONE
    }

    /**
     * True when a Watch Later item was originally saved before premiere and its release date has now arrived.
     */
    fun isNewlyReleasedSinceSaved(
        releasedAt: String,
        releaseInfo: String,
        savedAsUpcoming: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (!savedAsUpcoming) return false
        return !isUpcoming(releasedAt, releaseInfo, nowMs, zone)
    }

    /**
     * Sort key (epoch days) for ordering upcoming items chronologically; unknown dates go last.
     */
    fun upcomingSortEpochDay(releasedAt: String, releaseInfo: String = ""): Long {
        val parsed = parseReleaseDate(releasedAt, releaseInfo) ?: return Long.MAX_VALUE
        parsed.toLocalDate()?.let { return it.toEpochDay() }
        val m = parsed.month ?: 12
        return runCatching { LocalDate.of(parsed.year, m, 28).toEpochDay() }.getOrDefault(Long.MAX_VALUE)
    }
}
