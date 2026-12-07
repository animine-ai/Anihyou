package com.axiel7.anihyou.release.data.extension

import com.axiel7.anihyou.release.core.extension.CatalogEntryV1
import com.axiel7.anihyou.release.core.extension.ExtensionExecutionLimits
import com.axiel7.anihyou.release.core.extension.ExtensionRuntime
import com.axiel7.anihyou.release.core.extension.ExtensionRuntimeResult
import com.axiel7.anihyou.release.core.extension.NavigationCapability
import com.axiel7.anihyou.release.core.extension.NavigationContextV1
import com.axiel7.anihyou.release.core.extension.NavigationResponseEnvelopeV1
import com.axiel7.anihyou.release.core.extension.NavigationSeasonOutputV1
import com.axiel7.anihyou.release.core.extension.NavigationTargetKind
import com.axiel7.anihyou.release.core.extension.ProviderNavigationTargetV1
import java.security.MessageDigest
import java.time.Clock
import java.util.concurrent.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

data class NavigationDispatchResult(
    val target: ProviderNavigationTargetV1,
    val responseProvenance: List<ExtensionResponseProvenance>,
)

/** Navigation shares the release transport and never creates a release observation. */
class ProductionNavigationDispatcher(
    private val repository: VerifiedExtensionRepository,
    private val runtime: ExtensionRuntime,
    private val transport: DestinationBoundExtensionTransport,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun navigate(request: NavigationContextV1, generation: String): ProviderNavigationTargetV1? =
        navigateWithProvenance(request, generation)?.target

    suspend fun navigateWithProvenance(request: NavigationContextV1, generation: String): NavigationDispatchResult? =
        run(request, generation) { bytes, context, responses, extension, session ->
            NavigationWireCodecV1.decodeTargets(bytes, context, responses, extension.grantedHosts).targets
                .singleOrNull()?.let { NavigationDispatchResult(it, session.provenance.toList()) }
        }

    /** The provider's full series list, or null when the extension has none or the page was not read. */
    suspend fun catalog(request: NavigationContextV1, generation: String): List<CatalogEntryV1>? {
        require(request.targetKind == NavigationTargetKind.CATALOG)
        return run(request, generation) { bytes, context, _, _, _ -> NavigationWireCodecV1.decodeCatalog(bytes, context) }
    }

    /** One series' seasons and the episodes of the asked (or first shown) season. */
    suspend fun season(request: NavigationContextV1, generation: String): NavigationSeasonOutputV1? {
        require(request.targetKind == NavigationTargetKind.SEASON)
        return run(request, generation) { bytes, context, _, _, _ -> NavigationWireCodecV1.decodeSeason(bytes, context) }
    }

    private suspend fun <T> run(
        request: NavigationContextV1,
        generation: String,
        decode: (ByteArray, NavigationContextV1, List<NavigationResponseEnvelopeV1>, VerifiedExtensionPackage,
            ProductionExtensionHttpTransport.Session) -> T?,
    ): T? {
        require(generation.isNotBlank() && generation.length <= 128)
        NavigationWireCodecV1.encodeContext(request)
        // A tap must not fail because a background refresh holds the guest slot: wait for it, within reason.
        if (!acquireSlot()) return null
        try {
        val extension = repository.loadUsable(request.providerId) ?: return null
        val capability = when (request.targetKind) {
            NavigationTargetKind.EPISODE -> NavigationCapability.EPISODE_NAVIGATION
            // The full list and season pages are overview reading; they never open anything by themselves.
            NavigationTargetKind.OVERVIEW, NavigationTargetKind.CATALOG, NavigationTargetKind.SEASON ->
                NavigationCapability.OVERVIEW_NAVIGATION
        }
        require(capability in extension.navigationCapabilities &&
            extension.extensionId == request.extensionId && extension.providerId == request.providerId &&
            extension.grantedHosts.isNotEmpty() && extension.abiVersion == 1 &&
            extension.packageDigest.matches(Regex("[0-9a-f]{64}")) &&
            extension.moduleDigest == sha256(extension.moduleBytes))
        val pinnedModule = extension.moduleBytes
        val context = request.copy(observedAt = clock.instant().toString())
        val plan = NavigationWireCodecV1.decodePlan(
            invoke(extension.moduleDigest, pinnedModule, "plan_navigation",
                NavigationWireCodecV1.encodeContext(context), PLAN_LIMITS), context, extension.grantedHosts)
        // An extension that does not know the kind plans nothing (or fails): nothing to fetch.
        if (plan.requests.isEmpty()) return null
        val network = transport as? ProductionExtensionHttpTransport
            ?: error("navigation requires the production bound transport")
        val session = network.open(extension, generation)
        try {
            val responses = plan.requests.map { planned ->
                coroutineContext.ensureActive()
                val fetched = session.fetch(planned.requestId, "NAVIGATION", planned.url)
                NavigationResponseEnvelopeV1(fetched.requestId, fetched.status, fetched.httpStatus,
                    fetched.finalUrl, fetched.bodyUtf8, fetched.sourceHash)
            }
            coroutineContext.ensureActive()
            val input = NavigationWireCodecV1.encodeParseInput(context, responses, extension.grantedHosts)
            val limits = if (request.targetKind == NavigationTargetKind.CATALOG) CATALOG_LIMITS else PARSE_LIMITS
            val output = invoke(extension.moduleDigest, pinnedModule, "parse_navigation", input, limits)
            coroutineContext.ensureActive()
            return decode(output, context, responses, extension, session)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            session.close()
        }
        } finally {
            ExtensionExecutionSlot.active.set(false)
        }
    }

    private suspend fun acquireSlot(): Boolean {
        val deadline = System.nanoTime() + SLOT_WAIT_NANOS
        while (!ExtensionExecutionSlot.active.compareAndSet(false, true)) {
            if (System.nanoTime() > deadline) return false
            delay(50)
        }
        return true
    }

    private suspend fun invoke(digest: String, module: ByteArray, export: String, input: ByteArray,
        limits: ExtensionExecutionLimits): ByteArray {
        require(input.size <= limits.maxInputBytes)
        return when (val result = runtime.execute(digest, module, export, input, limits)) {
            is ExtensionRuntimeResult.Success -> result.outputUtf8.also {
                require(it.size <= limits.maxOutputBytes)
            }
            is ExtensionRuntimeResult.Failure -> error("navigation runtime failed: ${result.code}")
        }
    }

    private companion object {
        val PLAN_LIMITS = ExtensionExecutionLimits(256 * 1024, 64 * 1024, 32 * 1024 * 1024, 10_000_000, ExtensionHostCoordinator.DEADLINE_MILLIS)
        /**
         * A provider page is parsed whole. AniWorld's redesigned series pages cost 11 to 28 million fuel (measured with
         * tools/arex-cli: Solo Leveling 11.5M, Blue Box 15.2M, One Piece 27.6M), so the 10 million of before failed every
         * long series and the streaming link opened nothing. Navigation gets the ceiling release parsing gets.
         */
        val PARSE_LIMITS = ExtensionExecutionLimits(4 * 1024 * 1024, 64 * 1024, 32 * 1024 * 1024,
            ExtensionHostCoordinator.MAX_PARSE_FUEL_GRANT, ExtensionHostCoordinator.DEADLINE_MILLIS)
        /**
         * The full list is one 0.9 MB page: reading it, its 2514 series and 10381 other names cost 112 million fuel and
         * 14 ms of guest time on a desktop (tools/arex-cli, 7 Dec 2026); the answer is about 0.55 MB.
         */
        val CATALOG_LIMITS = ExtensionExecutionLimits(4 * 1024 * 1024, NavigationWireCodecV1.MAX_CATALOG_OUTPUT,
            32 * 1024 * 1024, 400_000_000, ExtensionHostCoordinator.DEADLINE_MILLIS)
        const val SLOT_WAIT_NANOS = 20_000_000_000L
        fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
