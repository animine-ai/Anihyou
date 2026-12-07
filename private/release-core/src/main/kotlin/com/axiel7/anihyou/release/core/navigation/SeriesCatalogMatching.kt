package com.axiel7.anihyou.release.core.navigation

import com.axiel7.anihyou.release.core.extension.CatalogEntryV1
import java.text.Normalizer
import java.util.Locale

/** What the details screen knows about a title: every AniList name and the episode total, if AniList has one. */
data class NavigationMediaHint(
    val titles: List<String>,
    val totalEpisodes: Int? = null,
    /** AniList still releases episodes, so the provider may have fewer than [totalEpisodes] for now. */
    val releasing: Boolean = false,
    /** Whether AniList lists a prequel; null when the relations are not loaded. */
    val hasPrequel: Boolean? = null,
) {
    init { require(titles.size <= 64) }
}

/** A provider series the user can pick when the list does not name one series unambiguously. */
data class SeriesCandidate(val seriesKey: String, val title: String)

/** Season marks taken from an AniList title such as "Attack on Titan Season 3 Part 2". */
data class SeasonMarks(val base: String, val season: Int?, val part: Int?)

sealed interface SeriesCatalogMatch {
    /**
     * One series names the title. [season] and [part] are what an AniList title names; [byTitle] is true when an AniList
     * name equals the shown title or key of the series rather than one of its alternative names.
     */
    data class Found(val entry: CatalogEntryV1, val season: Int?, val part: Int?, val byTitle: Boolean) : SeriesCatalogMatch
    data class Ambiguous(val candidates: List<SeriesCandidate>) : SeriesCatalogMatch
    data object NotFound : SeriesCatalogMatch
}

/**
 * Finds a series of a provider's full list from AniList's names. Only exact name equality (after the same normalization on
 * both sides) is taken without asking; everything else is offered as a choice, so a wrong page is never opened silently.
 */
class SeriesCatalogMatcher(entries: List<CatalogEntryV1>) {
    private val entries = entries
    private val byName = HashMap<String, MutableSet<Int>>()
    private val byToken = HashMap<String, MutableSet<Int>>()
    private val names: List<List<String>>

    init {
        names = entries.mapIndexed { index, entry ->
            val all = (listOf(entry.title, entry.providerSeriesKey.replace('-', ' ')) + entry.aliases)
                .map(::normalize).filter { it.isNotEmpty() }.distinct()
            all.forEach { name ->
                byName.getOrPut(name) { mutableSetOf() } += index
                name.split(' ').filter { it.length > 1 && it !in STOP_WORDS }.forEach { token ->
                    byToken.getOrPut(token) { mutableSetOf() } += index
                }
            }
            all
        }
    }

    fun match(hint: NavigationMediaHint): SeriesCatalogMatch {
        val titles = hint.titles.map(::normalize).filter { it.isNotEmpty() }.distinct()
        if (titles.isEmpty()) return SeriesCatalogMatch.NotFound
        // "Attack on Titan Season 3 Part 2" -> "attack on titan", season 3, part 2. Marks count from every AniList name.
        val marked = titles.map(::seasonMarks).filter { it.season != null || it.part != null }
        val season = marked.firstNotNullOfOrNull { it.season }
        val part = marked.firstNotNullOfOrNull { it.part }
        val exact = titles.flatMapTo(sortedSetOf()) { byName[it].orEmpty() }
        if (exact.size == 1) return found(exact.first(), titles, season, part)
        if (exact.size > 1) return SeriesCatalogMatch.Ambiguous(candidates(exact))
        val base = marked.flatMapTo(sortedSetOf()) { byName[it.base].orEmpty() }
        if (base.size == 1) return found(base.first(), marked.map { it.base }, season, part)
        if (base.size > 1) return SeriesCatalogMatch.Ambiguous(candidates(base))
        val scored = HashMap<Int, Double>()
        for (title in titles + marked.map { it.base }) {
            val tokens = title.split(' ').filter { it.length > 1 && it !in STOP_WORDS }.toSet()
            if (tokens.isEmpty()) continue
            tokens.flatMapTo(mutableSetOf()) { byToken[it].orEmpty() }.forEach { index ->
                val score = names[index].maxOf { dice(tokens, it) }
                if (score > (scored[index] ?: 0.0)) scored[index] = score
            }
        }
        val close = scored.filterValues { it >= MIN_SCORE }.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { entries[it.key].title })
            .take(MAX_CANDIDATES).map { it.key }
        return if (close.isEmpty()) SeriesCatalogMatch.NotFound else SeriesCatalogMatch.Ambiguous(candidates(close))
    }

    /** [seriesKey]'s entry with the season marks of [hint]'s titles; used for a series the user picked or kept. */
    fun describe(seriesKey: String, hint: NavigationMediaHint): SeriesCatalogMatch.Found? {
        val index = entries.indexOfFirst { it.providerSeriesKey == seriesKey }.takeIf { it >= 0 } ?: return null
        val titles = hint.titles.map(::normalize).filter { it.isNotEmpty() }.distinct()
        val marked = titles.map(::seasonMarks).filter { it.season != null || it.part != null }
        return found(index, titles + marked.map { it.base }, marked.firstNotNullOfOrNull { it.season },
            marked.firstNotNullOfOrNull { it.part })
    }

    private fun found(index: Int, names: List<String>, season: Int?, part: Int?): SeriesCatalogMatch.Found {
        val entry = entries[index]
        val own = setOf(normalize(entry.title), normalize(entry.providerSeriesKey.replace('-', ' ')))
        return SeriesCatalogMatch.Found(entry, season, part, names.any { it in own })
    }

    private fun candidates(indices: Collection<Int>) = indices.take(MAX_CANDIDATES).map {
        SeriesCandidate(entries[it].providerSeriesKey, entries[it].title)
    }

    private fun dice(tokens: Set<String>, name: String): Double {
        val other = name.split(' ').filter { it.length > 1 && it !in STOP_WORDS }.toSet()
        if (other.isEmpty()) return 0.0
        return 2.0 * tokens.count { it in other } / (tokens.size + other.size)
    }

    companion object {
        const val MIN_SCORE = 0.5
        const val MAX_CANDIDATES = 6
        private val STOP_WORDS = setOf("the", "no", "wa", "ga", "to", "of", "a", "an", "and", "der", "die", "das")
        private val MARKS = listOf(
            Regex("""\b(\d{1,2})(?:st|nd|rd|th) (season|part|cour)\b"""),
            Regex("""\b(season|part|cour|staffel|teil) (\d{1,2})\b"""),
        )
        private val TRAILING_NUMBER = Regex("""^(.+\D) ([2-9])$""")

        /** Lower case, accents removed, every run of non letters and digits one space. */
        fun normalize(value: String): String {
            val decomposed = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
            val out = StringBuilder(decomposed.length)
            var space = true
            for (c in decomposed) {
                when {
                    Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                    c.isLetterOrDigit() -> { out.append(c); space = false }
                    !space -> { out.append(' '); space = true }
                }
            }
            return out.toString().trim()
        }

        /** Season and part an already normalized title names, and the title without them. */
        fun seasonMarks(normalized: String): SeasonMarks {
            var base = normalized
            var season: Int? = null
            var part: Int? = null
            for (pattern in MARKS) {
                pattern.findAll(base).toList().forEach { match ->
                    val (first, second) = match.destructured
                    val (word, number) = if (first.first().isDigit()) second to first.toInt() else first to second.toInt()
                    if (word == "season" || word == "staffel") season = number else part = number
                }
                base = pattern.replace(base, " ")
            }
            base = base.replace(Regex(" +"), " ").trim()
            if (season == null && part == null) TRAILING_NUMBER.matchEntire(base)?.let {
                return SeasonMarks(it.groupValues[1].trim(), it.groupValues[2].toInt(), null)
            }
            return SeasonMarks(base, season, part)
        }
    }
}

/** Which provider season and episodes an AniList entry is, from the season list of its series page. */
object SeriesSeasonChoice {
    /**
     * The provider season for an AniList entry, or null when it cannot be told without guessing: a later part (it
     * continues a season's numbering), a named season the page does not have, or no season named for an entry that has a
     * prequel (or whose prequels are unknown) unless the series' own title named it.
     */
    fun season(seasons: List<Int>, match: SeriesCatalogMatch.Found, hasPrequel: Boolean?): Int? {
        if (match.part != null && match.part > 1) return null
        val real = seasons.filter { it >= 1 }.distinct()
        if (match.season != null) return match.season.takeIf { it in real }
        if (hasPrequel != false && !match.byTitle) return null
        if (real.size == 1) return real.single()
        // An entry without a prequel is the first season of a series that later got more.
        return if (hasPrequel == false) 1.takeIf { it in real } else null
    }

    /**
     * True when the provider season holds exactly this AniList entry with the same numbering: as many episodes as AniList
     * counts (fewer only while AniList still releases), and the asked episode among them.
     */
    fun sameNumbering(providerEpisodes: List<String>, hint: NavigationMediaHint, asked: Int): Boolean {
        val numbers = providerEpisodes.mapNotNull { it.toIntOrNull() }.toSet()
        if (asked !in numbers) return false
        val count = numbers.max()
        val total = hint.totalEpisodes ?: return hint.releasing
        return if (hint.releasing) count <= total else count == total
    }
}
