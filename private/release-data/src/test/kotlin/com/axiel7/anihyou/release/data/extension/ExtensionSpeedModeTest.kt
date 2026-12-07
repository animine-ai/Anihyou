package com.axiel7.anihyou.release.data.extension

import com.axiel7.anihyou.release.core.extension.ExtensionExecutionLimits
import com.axiel7.anihyou.release.core.extension.ExtensionId
import com.axiel7.anihyou.release.core.extension.ExtensionResponseStatus
import com.axiel7.anihyou.release.core.extension.ExtensionRuntime
import com.axiel7.anihyou.release.core.extension.ExtensionRuntimeResult
import com.axiel7.anihyou.release.core.extension.ExtensionTargetV1
import com.axiel7.anihyou.release.core.extension.InstallmentV1
import com.axiel7.anihyou.release.core.extension.ObservationInstallmentKind
import com.axiel7.anihyou.release.core.extension.ObservationTrack
import com.axiel7.anihyou.release.core.extension.ProviderId
import com.axiel7.anihyou.release.core.extension.RequestSpec
import com.axiel7.anihyou.release.core.extension.ResponseEnvelope
import com.axiel7.anihyou.release.core.extension.SourceRole
import com.axiel7.anihyou.release.core.source.ExtensionFetchMode
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed mode may only change how many requests run at once, never which requests run or which answers count. */
class ExtensionSpeedModeTest {
    @Test
    fun `more than four due pages are planned in calls of four and every answer is kept`() = runBlocking {
        val runtime = PlanningRuntime()
        val transport = RecordingTransport()
        val targets = (1..10).map(::target)
        val result = coordinator(runtime, transport)
            .execute(request(setOf(SourceRole.CALENDAR, SourceRole.DIRECT), targets, ExtensionFetchMode.SPEED))

        result as ExtensionHostResult.Completed
        // Plan calls: calendar plus the first four pages, then four, then two; the later calls only plan pages.
        assertEquals(listOf(4, 4, 2), runtime.plannedTargets)
        assertEquals(listOf(setOf("CALENDAR", "DIRECT"), setOf("DIRECT"), setOf("DIRECT")), runtime.plannedRoles)
        assertEquals(11, transport.urls.size)
        assertEquals(11, result.requestRoles.size)
        assertEquals(10, result.requestRoles.values.count { it == SourceRole.DIRECT })
        // One observation per page, each under the unique host id, and every report matches a request.
        val direct = result.observations.filter { it.sourceRole == SourceRole.DIRECT }
        assertEquals(targets.map { it.installment.number }.toSet(), direct.map { it.installment.number }.toSet())
        assertEquals(result.requestRoles.keys, result.reports.map { it.requestId }.toSet())
        assertEquals(result.requestRoles.filterValues { it == SourceRole.DIRECT }.keys, direct.map { it.requestId }.toSet())
        assertFalse(result.throttled)
    }

    @Test
    fun `speed overlaps fetches while stable asks one at a time, and both parse in plan order`() = runBlocking {
        for ((mode, maxExpected) in listOf(ExtensionFetchMode.STABLE to 1, ExtensionFetchMode.SPEED to 4)) {
            val runtime = PlanningRuntime()
            val transport = RecordingTransport(delayMillis = 40)
            val result = coordinator(runtime, transport)
                .execute(request(setOf(SourceRole.CALENDAR, SourceRole.DIRECT), (1..7).map(::target), mode))
            assertTrue(result is ExtensionHostResult.Completed)
            assertEquals(mode.name, maxExpected, transport.maxInFlight.get())
            assertEquals(mode.name, listOf("calendar") + (0..3).map { "direct-$it" } + (0..2).map { "b1-direct-$it" },
                runtime.parsedHostOrder)
        }
    }

    @Test
    fun `a 429 marks the run as throttled without dropping the other answers`() = runBlocking {
        val transport = RecordingTransport(status429For = "/anime/series/staffel-1/episode-2")
        val result = coordinator(PlanningRuntime(), transport)
            .execute(request(setOf(SourceRole.CALENDAR, SourceRole.DIRECT), (1..3).map(::target), ExtensionFetchMode.SPEED))

        result as ExtensionHostResult.Completed
        assertTrue(result.throttled)
        assertEquals(4, result.reports.size)
        assertEquals(3, result.observations.count { it.sourceRole == SourceRole.DIRECT } + 1)
    }

    private fun coordinator(runtime: ExtensionRuntime, transport: DestinationBoundExtensionTransport) =
        ExtensionHostCoordinator(
            repository = object : VerifiedExtensionRepository {
                override suspend fun loadUsable(providerId: ProviderId) = extensionPackage()
            },
            runtime = runtime,
            transport = transport,
            observationPolicy = ExtensionObservationPolicy { _, _ -> true },
            clock = Clock.fixed(Instant.parse("2026-12-07T07:00:00Z"), ZoneOffset.UTC),
            enabled = { true },
        )

    private fun request(roles: Set<SourceRole>, targets: List<ExtensionTargetV1>, mode: ExtensionFetchMode) =
        ExtensionRunRequest(ProviderId.parse("de.aniworld"), "speed-generation-1", roles, targets, mode)

    private fun target(episode: Int) = ExtensionTargetV1("token-$episode", "series", null, 1, 1,
        InstallmentV1(ObservationInstallmentKind.EPISODE, episode.toString()), ObservationTrack.DE_SUB)

    /** Plans like the signed AniWorld extension: the asked roles, then at most four pages as direct-<index>. */
    private class PlanningRuntime : ExtensionRuntime {
        val plannedTargets = Collections.synchronizedList(mutableListOf<Int>())
        val plannedRoles = Collections.synchronizedList(mutableListOf<Set<String>>())
        val parsedHostOrder = Collections.synchronizedList(mutableListOf<String>())
        private val planCalls = AtomicInteger()

        override suspend fun execute(moduleDigest: String, moduleBytes: ByteArray, exportName: String,
            inputUtf8: ByteArray, limits: ExtensionExecutionLimits): ExtensionRuntimeResult = when (exportName) {
            "plan_requests" -> {
                val context = ExtensionWireCodec.decodePlanInput(inputUtf8).context
                planCalls.incrementAndGet()
                plannedTargets += context.targets.size
                plannedRoles += context.sourceRoles.map { it.name }.toSet()
                val requests = buildList {
                    if (SourceRole.CALENDAR in context.sourceRoles)
                        add("""{"requestId":"calendar","sourceRole":"CALENDAR","url":"https://aniworld.to/calendar","method":"GET","targetToken":null}""")
                    if (SourceRole.DIRECT in context.sourceRoles) context.targets.take(4).forEachIndexed { index, t ->
                        add("""{"requestId":"direct-$index","sourceRole":"DIRECT","url":"https://aniworld.to/anime/series/staffel-1/episode-${t.installment.number}","method":"GET","targetToken":"${t.targetToken}"}""")
                    }
                }
                ExtensionRuntimeResult.Success("""{"schemaVersion":1,"requests":${requests.joinToString(prefix = "[", postfix = "]")}}""".toByteArray())
            }
            "parse_responses" -> {
                val input = ExtensionWireCodec.decodeParseInput(inputUtf8)
                val response = input.responses.single()
                // The guest only ever sees the ids it planned; the batch is recovered from the target set.
                val batch = input.context.targets.firstOrNull()?.let { first ->
                    (first.installment.number!!.toInt() - 1) / 4 } ?: 0
                parsedHostOrder += if (batch == 0) response.requestId else "b$batch-${response.requestId}"
                val observations = if (response.status != ExtensionResponseStatus.OK) "[]" else if (response.sourceRole == SourceRole.DIRECT) {
                    val index = response.requestId.removePrefix("direct-").toInt()
                    val t = input.context.targets[index]
                    """[{"schemaVersion":1,"extensionId":"de.aniworld","providerId":"de.aniworld","requestId":"${response.requestId}","sourceRole":"DIRECT","providerSeriesKey":"series","rawTitle":"Series","sourceSeason":1,"navigationSeason":1,"installment":{"kind":"EPISODE","number":"${t.installment.number}"},"track":"DE_SUB","claimKind":"DIRECT_AVAILABILITY","sourceDateText":null,"sourceTimeText":null,"sourceRawText":null,"parsedTimestamp":null,"approximate":false,"scheduleMarker":"NONE","correctionMarker":null,"sourceUrl":"${response.finalUrl}","sourceHash":"${response.sourceHash}","diagnostics":[]}]"""
                } else "[]"
                val outcome = if (response.status == ExtensionResponseStatus.OK) "SUCCESS" else "FAILURE"
                ExtensionRuntimeResult.Success("""{"schemaVersion":1,"observations":$observations,"responseReports":[{"requestId":"${response.requestId}","outcome":"$outcome","diagnostics":[]}]}""".toByteArray())
            }
            else -> ExtensionRuntimeResult.Failure(com.axiel7.anihyou.release.core.extension.ExtensionRuntimeErrorCode.ABI_MISMATCH)
        }
    }

    private class RecordingTransport(
        private val delayMillis: Long = 0,
        private val status429For: String? = null,
    ) : DestinationBoundExtensionTransport {
        override val dnsDestinationBindingVerified = true
        val urls = Collections.synchronizedList(mutableListOf<String>())
        val maxInFlight = AtomicInteger()
        private val inFlight = AtomicInteger()

        override suspend fun execute(extension: VerifiedExtensionPackage, request: RequestSpec): ResponseEnvelope {
            urls += request.url
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now, ::maxOf)
            try {
                delay(delayMillis)
            } finally {
                inFlight.decrementAndGet()
            }
            if (status429For != null && request.url.endsWith(status429For)) return ResponseEnvelope(request.requestId,
                request.sourceRole, ExtensionResponseStatus.TRANSPORT_FAILURE, 429, request.url, null, null)
            val body = "<html>${request.url}</html>"
            return ResponseEnvelope(request.requestId, request.sourceRole, ExtensionResponseStatus.OK, 200,
                request.url, body, sha256(body.toByteArray()))
        }
    }

    companion object {
        private val module = byteArrayOf(0, 97, 115, 109, 1, 0, 0, 0)

        private fun extensionPackage() = VerifiedExtensionPackage(
            extensionId = ExtensionId.parse("de.aniworld"),
            providerId = ProviderId.parse("de.aniworld"),
            displayName = "AniWorld",
            publisherId = "fixture-publisher",
            signingKeyId = "fixture-key-1",
            trustRootVersion = 1,
            releaseSequence = 1,
            abiVersion = 1,
            policyVersion = 1,
            packageDigest = sha256("fixture-package".toByteArray()),
            manifestDigest = sha256("fixture-manifest".toByteArray()),
            moduleDigest = sha256(module),
            moduleBytes = module,
            grantedRoles = setOf(SourceRole.CALENDAR, SourceRole.DIRECT),
            navigationCapabilities = emptySet(),
            grantedHosts = setOf("aniworld.to"),
            runtimeVersion = "fixture-runtime",
        )

        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
