package com.axiel7.anihyou.release.core.navigation

import com.axiel7.anihyou.release.core.extension.CatalogEntryV1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesCatalogMatchingTest {
    // Names as AniWorld's /animes list carries them (fixture catalog.html of the extension).
    private val entries = listOf(
        CatalogEntryV1("attack-on-titan", "Attack on Titan", listOf("shingeki no kyojin", "进撃の巨人", "l'attaque des titans")),
        CatalogEntryV1("frieren-beyond-journeys-end", "Frieren: Beyond Journey's End",
            listOf("sōsō no frieren", "sousou no frieren", "frieren – nach dem ende der reise")),
        CatalogEntryV1("hacksign", ".hack//SIGN", listOf("hack sign", ".hack//tasogare no udewa densetsu")),
        CatalogEntryV1("monogatari", "Monogatari", listOf("bakemonogatari")),
        CatalogEntryV1("bakemonogatari", "Bakemonogatari", emptyList()),
    )
    private val matcher = SeriesCatalogMatcher(entries)

    private fun hint(vararg titles: String) = NavigationMediaHint(titles.toList())

    @Test fun `an AniList name equal to the series title is found and marked as by title`() {
        val found = matcher.match(hint("Shingeki no Kyojin", "Attack on Titan", "進撃の巨人")) as SeriesCatalogMatch.Found
        assertEquals("attack-on-titan", found.entry.providerSeriesKey)
        assertTrue(found.byTitle)
        assertNull(found.season)
    }

    @Test fun `an alternative name finds the series but is not by title`() {
        val found = matcher.match(hint("Sousou no Frieren")) as SeriesCatalogMatch.Found
        assertEquals("frieren-beyond-journeys-end", found.entry.providerSeriesKey)
        assertFalse(found.byTitle)
    }

    @Test fun `accents and punctuation are normalized on both sides`() {
        val found = matcher.match(hint("Sōsō no Frieren")) as SeriesCatalogMatch.Found
        assertEquals("frieren-beyond-journeys-end", found.entry.providerSeriesKey)
        assertEquals("hacksign", (matcher.match(hint(".hack//Sign")) as SeriesCatalogMatch.Found).entry.providerSeriesKey)
    }

    @Test fun `season and part marks are read and the base name finds the series`() {
        val found = matcher.match(hint("Shingeki no Kyojin Season 3 Part 2", "Attack on Titan Season 3 Part 2"))
            as SeriesCatalogMatch.Found
        assertEquals("attack-on-titan", found.entry.providerSeriesKey)
        assertEquals(3, found.season)
        assertEquals(2, found.part)
        assertTrue(found.byTitle)
        val ordinal = matcher.match(hint("Shingeki no Kyojin 2nd Season")) as SeriesCatalogMatch.Found
        assertEquals(2, ordinal.season)
        val trailing = matcher.match(hint("Attack on Titan 2")) as SeriesCatalogMatch.Found
        assertEquals(2, trailing.season)
    }

    @Test fun `two series with the same name are offered as a choice`() {
        val choice = matcher.match(hint("Bakemonogatari")) as SeriesCatalogMatch.Ambiguous
        assertEquals(setOf("monogatari", "bakemonogatari"), choice.candidates.map { it.seriesKey }.toSet())
    }

    @Test fun `a similar but not equal name is only offered, never opened`() {
        val choice = matcher.match(hint("Frieren")) as SeriesCatalogMatch.Ambiguous
        assertEquals("frieren-beyond-journeys-end", choice.candidates.first().seriesKey)
    }

    @Test fun `an unknown title is not found`() {
        assertEquals(SeriesCatalogMatch.NotFound, matcher.match(hint("Completely Different Show")))
        assertEquals(SeriesCatalogMatch.NotFound, matcher.match(hint()))
    }

    @Test fun `describe gives the marks of the AniList titles for a kept series`() {
        val found = matcher.describe("attack-on-titan", hint("Attack on Titan Season 2"))!!
        assertEquals(2, found.season)
        assertTrue(found.byTitle)
        assertNull(matcher.describe("missing", hint("x")))
    }

    private fun found(season: Int? = null, part: Int? = null, byTitle: Boolean = true) =
        SeriesCatalogMatch.Found(entries.first(), season, part, byTitle)

    @Test fun `a named season is used only when the page has it`() {
        assertEquals(3, SeriesSeasonChoice.season(listOf(1, 2, 3, 4), found(season = 3), hasPrequel = true))
        assertNull(SeriesSeasonChoice.season(listOf(1, 2), found(season = 3), hasPrequel = true))
    }

    @Test fun `a later part is never guessed`() {
        assertNull(SeriesSeasonChoice.season(listOf(1, 2, 3), found(season = 3, part = 2), hasPrequel = true))
        assertEquals(3, SeriesSeasonChoice.season(listOf(1, 2, 3), found(season = 3, part = 1), hasPrequel = true))
    }

    @Test fun `without a season mark only the first entry or an only season is taken`() {
        assertEquals(1, SeriesSeasonChoice.season(listOf(1, 2, 3), found(), hasPrequel = false))
        assertEquals(1, SeriesSeasonChoice.season(listOf(1), found(), hasPrequel = null))
        assertNull(SeriesSeasonChoice.season(listOf(1, 2), found(), hasPrequel = null))
        assertNull(SeriesSeasonChoice.season(listOf(1, 2), found(), hasPrequel = true))
        // Found only by an alternative name, with unknown or existing prequels: no guess even for one season.
        assertNull(SeriesSeasonChoice.season(listOf(1), found(byTitle = false), hasPrequel = null))
        assertEquals(1, SeriesSeasonChoice.season(listOf(1, 2), found(byTitle = false), hasPrequel = false))
    }

    @Test fun `numbering must match the AniList count`() {
        val twelve = (1..12).map(Int::toString)
        val finished = NavigationMediaHint(listOf("x"), totalEpisodes = 12)
        assertTrue(SeriesSeasonChoice.sameNumbering(twelve, finished, asked = 5))
        assertFalse(SeriesSeasonChoice.sameNumbering(twelve + "13", finished, asked = 5))
        assertFalse(SeriesSeasonChoice.sameNumbering(twelve.take(11), finished, asked = 5))
        assertFalse(SeriesSeasonChoice.sameNumbering(twelve, finished, asked = 13))
        val releasing = NavigationMediaHint(listOf("x"), totalEpisodes = 24, releasing = true)
        assertTrue(SeriesSeasonChoice.sameNumbering(twelve, releasing, asked = 12))
        assertTrue(SeriesSeasonChoice.sameNumbering(twelve, NavigationMediaHint(listOf("x"), releasing = true), asked = 3))
        assertFalse(SeriesSeasonChoice.sameNumbering(twelve, NavigationMediaHint(listOf("x")), asked = 3))
    }
}
