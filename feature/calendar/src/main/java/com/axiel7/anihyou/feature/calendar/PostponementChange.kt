package com.axiel7.anihyou.feature.calendar

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * The date change a source line states, such as `S01 E07 📅 23.11.2026 ▼ 07.12.2026 (sub)`: the old and the new
 * day, plus whatever else the line says once its coordinates, dates and track are taken out. The coordinates and the
 * track are shown from the structured notice already, so repeating them would only say the same thing twice.
 */
data class PostponementChange(val from: LocalDate, val to: LocalDate, val rest: String?) {
    val days: Long get() = ChronoUnit.DAYS.between(from, to)

    companion object {
        private val DATES = Regex("""(\d{1,2})\.(\d{1,2})\.(\d{4})\s*[▼▲]\s*(\d{1,2})\.(\d{1,2})\.(\d{4})""")
        private val COORDINATES = Regex("""^\s*•?\s*S\d{1,4}(\s+(E|F|SP)\d[\w.-]{0,15})?""", RegexOption.IGNORE_CASE)
        private val TRACKS = Regex("""[(\[]\s*(ger-?)?(sub|dub)(\s*[+/&]\s*(ger-?)?(sub|dub))?\s*[)\]]""", RegexOption.IGNORE_CASE)
        private val DECORATION = Regex("""[📅🗓⚠🚨ℹ️]""")

        /** Null when the line holds no `dd.MM.yyyy ▼|▲ dd.MM.yyyy` pair with two real days. */
        fun parse(raw: String?): PostponementChange? {
            if (raw.isNullOrBlank()) return null
            val match = DATES.find(raw) ?: return null
            val v = match.groupValues.drop(1).map { it.toInt() }
            val from = runCatching { LocalDate.of(v[2], v[1], v[0]) }.getOrNull() ?: return null
            val to = runCatching { LocalDate.of(v[5], v[4], v[3]) }.getOrNull() ?: return null
            val rest = raw.removeRange(match.range)
                .replace(COORDINATES, "")
                .replace(TRACKS, "")
                .replace(DECORATION, "")
                .replace(Regex("""\s+"""), " ")
                .trim(' ', '-', '–', '·', ',', ':')
            return PostponementChange(from, to, rest.ifBlank { null })
        }
    }
}
