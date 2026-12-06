package com.axiel7.anihyou.feature.calendar

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostponementChangeTest {
    // The lines AniWorld listed on 6 December 2026, as the extension hands them over.
    @Test fun readsTheLiveShapes() {
        val sub = PostponementChange.parse("S01 E07 📅 23.11.2026 ▼ 07.12.2026 (sub)")!!
        assertEquals(LocalDate.of(2026, 11, 23), sub.from)
        assertEquals(LocalDate.of(2026, 12, 7), sub.to)
        assertEquals(14, sub.days)
        assertNull(sub.rest)
        val tight = PostponementChange.parse("S01 E07 📅14.12.2026 ▼ 28.12.2026 (dub)")!!
        assertEquals(LocalDate.of(2026, 12, 14), tight.from)
        assertNull(tight.rest)
        val both = PostponementChange.parse("S01 E11 (sub+dub) 📅12.12.2026 ▼ 19.12.2026")!!
        assertEquals(7, both.days)
        assertNull(both.rest)
    }

    @Test fun keepsAnExplanationAndAcceptsAnEarlierDay() {
        val change = PostponementChange.parse("S02 (sub) 📅 01.01.2027 ▲ 20.12.2026 Staffel kommt früher")!!
        assertEquals(-12, change.days)
        assertEquals("Staffel kommt früher", change.rest)
    }

    @Test fun refusesTextWithoutTwoRealDays() {
        assertNull(PostponementChange.parse(null))
        assertNull(PostponementChange.parse("Verschoben auf den 13.12."))
        assertNull(PostponementChange.parse("S01 E01 📅 31.02.2026 ▼ 07.03.2026"))
    }
}
