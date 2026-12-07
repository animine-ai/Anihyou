package com.axiel7.anihyou.release.data.repository

import com.axiel7.anihyou.release.core.extension.ExtensionExecutionReceipt
import com.axiel7.anihyou.release.core.extension.ExtensionId
import com.axiel7.anihyou.release.core.extension.ExtensionReportOutcome
import com.axiel7.anihyou.release.core.extension.ProviderId
import com.axiel7.anihyou.release.core.extension.ResponseReportV1
import com.axiel7.anihyou.release.core.extension.SourceRole
import com.axiel7.anihyou.release.data.extension.ExtensionHostResult
import com.axiel7.anihyou.release.data.extension.ExtensionResponseProvenance
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The device report of 7 December 2026: lists held back by the 60 s floor, three of four episode pages answered. */
class ExtensionUsableRolesTest {
    private val roles = mapOf(
        "calendar" to SourceRole.CALENDAR,
        "direct-0" to SourceRole.DIRECT, "direct-1" to SourceRole.DIRECT,
        "direct-2" to SourceRole.DIRECT, "direct-3" to SourceRole.DIRECT,
    )

    @Test fun answeredEpisodePagesCountWhileAMissingOneStaysOut() {
        val result = result(answered = setOf("direct-1", "direct-2", "direct-3"))
        assertEquals(setOf(SourceRole.DIRECT), usableRolesOf(result))
        assertEquals(setOf("direct-0"), unansweredDirectRequests(result))
    }

    @Test fun aListPageStillNeedsEveryRequestAndNoPageMeansNoDirect() {
        val result = result(answered = emptySet())
        assertEquals(emptySet<SourceRole>(), usableRolesOf(result))
        assertEquals(roles.keys - "calendar", unansweredDirectRequests(result))
        assertEquals(setOf(SourceRole.CALENDAR, SourceRole.DIRECT),
            usableRolesOf(result(answered = roles.keys)))
    }

    @Test fun anAnswerWithAFailedReportIsNotAnswered() {
        val result = result(answered = setOf("direct-0", "direct-1"), failedReports = setOf("direct-1"))
        assertEquals(setOf("direct-1", "direct-2", "direct-3"), unansweredDirectRequests(result))
    }

    private fun result(answered: Set<String>, failedReports: Set<String> = emptySet()) = ExtensionHostResult.Completed(
        receipt = ExtensionExecutionReceipt(
            receiptId = "r", generationId = "g", extensionId = ExtensionId.parse("de.aniworld"),
            providerId = ProviderId.parse("aniworld"), publisherId = "p", signingKeyId = "k", trustRootVersion = 1,
            packageDigest = "a".repeat(64), manifestDigest = "b".repeat(64), moduleDigest = "c".repeat(64),
            releaseSequence = 1, abiVersion = 1, policyVersion = 1, runtimeVersion = "test",
            startedAt = "2026-12-07T09:29:02Z", completedAt = "2026-12-07T09:29:04Z",
        ),
        observations = emptyList(),
        reports = roles.keys.map { id ->
            ResponseReportV1(id, if (id in answered && id !in failedReports) ExtensionReportOutcome.SUCCESS
                else ExtensionReportOutcome.FAILURE, emptyList())
        },
        responseProvenance = answered.map { id ->
            ExtensionResponseProvenance(id, "https://aniworld.to/$id", 200, emptyMap(), "d".repeat(64), 10, 0,
                "8.8.8.8", Instant.parse("2026-12-07T09:29:03Z"))
        },
        requestRoles = roles,
    )
}
