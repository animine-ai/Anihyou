package com.axiel7.anihyou.release.data.extension

import com.axiel7.anihyou.release.core.extension.ExtensionContextV1
import com.axiel7.anihyou.release.core.extension.ExtensionExecutionLimits
import com.axiel7.anihyou.release.core.extension.ExtensionExecutionReceipt
import com.axiel7.anihyou.release.core.extension.ExtensionId
import com.axiel7.anihyou.release.core.extension.ExtensionMethod
import com.axiel7.anihyou.release.core.extension.NavigationCapability
import com.axiel7.anihyou.release.core.extension.ExtensionResponseStatus
import com.axiel7.anihyou.release.core.extension.ExtensionRuntime
import com.axiel7.anihyou.release.core.extension.ExtensionRuntimeResult
import com.axiel7.anihyou.release.core.extension.ExtensionTargetV1
import com.axiel7.anihyou.release.core.extension.ParseInputV1
import com.axiel7.anihyou.release.core.extension.ParseOutputV1
import com.axiel7.anihyou.release.core.extension.PlanInputV1
import com.axiel7.anihyou.release.core.extension.ProviderId
import com.axiel7.anihyou.release.core.extension.ProviderObservationV1
import com.axiel7.anihyou.release.core.extension.RequestSpec
import com.axiel7.anihyou.release.core.extension.ResponseEnvelope
import com.axiel7.anihyou.release.core.extension.ResponseReportV1
import com.axiel7.anihyou.release.core.extension.SourceRole
import com.axiel7.anihyou.release.core.log.AppLog
import com.axiel7.anihyou.release.core.source.ExtensionFetchMode
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class ExtensionHostFailureCode {
    BUSY,
    DISABLED,
    HOST_VALIDATION_FAILED,
    NO_TRUSTED_EXTENSION,
    OBSERVATION_POLICY_REJECTED,
    RUNTIME_FAILURE,
    TRANSPORT_NOT_READY,
}

/** Metadata and module bytes are returned only by a verifier-backed repository. */
class VerifiedExtensionPackage internal constructor(
    val extensionId: ExtensionId,
    val providerId: ProviderId,
    val displayName: String,
    val publisherId: String,
    val signingKeyId: String,
    val trustRootVersion: Long,
    val releaseSequence: Long,
    val abiVersion: Int,
    val policyVersion: Int,
    val packageDigest: String,
    val manifestDigest: String,
    val moduleDigest: String,
    moduleBytes: ByteArray,
    val grantedRoles: Set<SourceRole>,
    val navigationCapabilities: Set<NavigationCapability>,
    /** Host-policy intersection with signed manifest grants; exact DNS names only. */
    val grantedHosts: Set<String>,
    val runtimeVersion: String,
) {
    private val moduleContent = moduleBytes.copyOf()
    val moduleBytes: ByteArray get() = moduleContent.copyOf()

    /** Monotonic host lifecycle token; unlike the digest it also fences ABA reinstalls. */
    var packageGeneration: Long = 0
        internal set
}

/**
 * The repository must return an already signature- and digest-verified package,
 * apply expiry/high-water/revocation rules, and select only a still-trusted LKG.
 * It must return null rather than expose an unsigned, revoked or expired new install.
 */
interface VerifiedExtensionRepository {
    suspend fun loadUsable(providerId: ProviderId): VerifiedExtensionPackage?
}

/**
 * Production implementations must bind validated DNS answers to the actual socket,
 * revalidate each redirect, reserve every wire attempt durably and enforce body/time
 * ceilings. An unproven implementation is refused before any network call.
 */
interface DestinationBoundExtensionTransport {
    val dnsDestinationBindingVerified: Boolean

    suspend fun execute(extension: VerifiedExtensionPackage, request: RequestSpec): ResponseEnvelope
}

/** Host-owned policy gate. It can grant Authority only for an explicitly approved signed tuple. */
fun interface ExtensionObservationPolicy {
    fun allows(extension: VerifiedExtensionPackage, observation: ProviderObservationV1): Boolean
}

data class ExtensionRunRequest(
    val providerId: ProviderId,
    val generationId: String,
    val sourceRoles: Set<SourceRole>,
    val targets: List<ExtensionTargetV1>,
    /** How many requests may run at once; every planned request is fetched and parsed in both modes. */
    val fetchMode: ExtensionFetchMode = ExtensionFetchMode.STABLE,
)

sealed interface ExtensionHostResult {
    data class Completed(
        val receipt: ExtensionExecutionReceipt,
        val observations: List<ProviderObservationV1>,
        val reports: List<ResponseReportV1>,
        val responseProvenance: List<ExtensionResponseProvenance> = emptyList(),
        val requestRoles: Map<String, SourceRole> = emptyMap(),
        /** The source pushed back in this run (429, 503, or a connection that failed or timed out). */
        val throttled: Boolean = false,
    ) : ExtensionHostResult

    data class Failed(val code: ExtensionHostFailureCode) : ExtensionHostResult
}

/** Generic V3 seam. It has no references to embedded providers, parsers, Room or R2. */
class ExtensionHostCoordinator(
    private val repository: VerifiedExtensionRepository,
    private val runtime: ExtensionRuntime,
    private val transport: DestinationBoundExtensionTransport?,
    private val observationPolicy: ExtensionObservationPolicy,
    private val clock: Clock = Clock.systemUTC(),
    /** False by default; production execution remains disabled until trust/runtime gates close. */
    private val enabled: () -> Boolean = { false },
    parseFuelByExtensionId: Map<ExtensionId, Long> = emptyMap(),
) {
    private val parseFuelGrants = parseFuelByExtensionId.toMap().also { grants ->
        require(grants.values.all { it in 10_000_000L..MAX_PARSE_FUEL_GRANT })
    }

    suspend fun execute(request: ExtensionRunRequest): ExtensionHostResult {
        if (!enabled()) return ExtensionHostResult.Failed(ExtensionHostFailureCode.DISABLED)
        if (request.generationId.isBlank() || request.generationId.length > 128 || request.sourceRoles.isEmpty()) {
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
        }
        if (!ExtensionExecutionSlot.active.compareAndSet(false, true)) {
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.BUSY)
        }
        try {
            val packageInfo = repository.loadUsable(request.providerId)
                ?: return ExtensionHostResult.Failed(ExtensionHostFailureCode.NO_TRUSTED_EXTENSION)
            val moduleBytes = packageInfo.moduleBytes
            if (moduleBytes.size !in MIN_MODULE_BYTES..MAX_MODULE_BYTES) {
                return ExtensionHostResult.Failed(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
            }
            if (!validPackage(packageInfo, request, moduleBytes)) {
                return ExtensionHostResult.Failed(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
            }
            val networkTransport = transport
                ?: return ExtensionHostResult.Failed(ExtensionHostFailureCode.TRANSPORT_NOT_READY)
            if (!networkTransport.dnsDestinationBindingVerified) {
                return ExtensionHostResult.Failed(ExtensionHostFailureCode.TRANSPORT_NOT_READY)
            }

            val startedAt = clock.instant()
            val context = ExtensionContextV1(
                extensionId = packageInfo.extensionId,
                providerId = packageInfo.providerId,
                sourceRoles = request.sourceRoles.sortedBy(SourceRole::ordinal),
                observedAt = startedAt.toString(),
                targets = request.targets,
            )
            // ABI v1 lets one plan name at most four episode pages. More due pages are planned in further calls of
            // four, each with only the Direct role and its own targets, so the signed extension stays unchanged.
            val profile = ExtensionNetworkProfile.of(request.fetchMode)
            val directTargets = if (SourceRole.DIRECT in context.sourceRoles) context.targets else emptyList()
            val planContexts = if (directTargets.size <= DIRECT_PER_PLAN) listOf(context)
                else directTargets.chunked(DIRECT_PER_PLAN).mapIndexed { index, chunk ->
                    if (index == 0) context.copy(targets = chunk)
                    else context.copy(sourceRoles = listOf(SourceRole.DIRECT), targets = chunk)
                }
            val plannedRequests = ArrayList<PlannedRequest>()
            planContexts.forEachIndexed { batch, planContext ->
                val planBytes = executeRuntime(
                    packageInfo,
                    moduleBytes,
                    "plan_requests",
                    ExtensionWireCodec.encodePlanInput(PlanInputV1(schemaVersion = 1, context = planContext)),
                )
                ExtensionWireCodec.decodePlanOutput(planBytes, planContext).requests.forEach { guest ->
                    // The host id is unique across the plan calls; the guest keeps seeing its own id.
                    val hostId = if (batch == 0) guest.requestId else "b$batch-${guest.requestId}"
                    require(hostId.length <= 64)
                    plannedRequests += PlannedRequest(guest.copy(requestId = hostId), guest, planContext)
                }
            }
            require(plannedRequests.map { it.host.requestId }.distinct().size == plannedRequests.size)

            val allObservations = ArrayList<ProviderObservationV1>()
            val allReports = ArrayList<ResponseReportV1>()
            val allProvenance = ArrayList<ExtensionResponseProvenance>()
            val networkSession = (networkTransport as? ProductionExtensionHttpTransport)
                ?.open(packageInfo, request.generationId, profile)
            val fetchStarted = System.nanoTime()
            var parseNanos = 0L
            var throttled = false
            val failure: ExtensionHostFailureCode? = try {
                coroutineScope {
                    // Every planned request is fetched; identical URLs only once. Up to `parallel` run at once, and each
                    // answer is parsed in plan order as soon as it is in, while the later ones are still loading.
                    val gate = Semaphore(profile.parallel)
                    val fetches = LinkedHashMap<PhysicalRequestKey, Pair<String, Deferred<ResponseEnvelope>>>()
                    plannedRequests.forEach { planned ->
                        validateRequestUrl(planned.host, packageInfo.grantedHosts)
                        val key = PhysicalRequestKey(planned.host.method, normalizeUrl(planned.host.url))
                        if (key in fetches) return@forEach
                        val physical = planned.host.copy(url = key.normalizedUrl)
                        fetches[key] = physical.requestId to async {
                            gate.withPermit {
                                networkSession?.fetch(physical.requestId, physical.sourceRole.name, physical.url)?.let { fetched ->
                                    ResponseEnvelope(fetched.requestId, physical.sourceRole, fetched.status,
                                        fetched.httpStatus, fetched.finalUrl, fetched.bodyUtf8, fetched.sourceHash)
                                } ?: networkTransport.execute(packageInfo, physical)
                            }.also { validateResponse(physical, it, packageInfo.grantedHosts) }
                        }
                    }
                    for (planned in plannedRequests) {
                        val key = PhysicalRequestKey(planned.host.method, normalizeUrl(planned.host.url))
                        val (fetchId, deferred) = fetches.getValue(key)
                        val fetched = deferred.await()
                        if (fetched.httpStatus == 429 || fetched.httpStatus == 503 ||
                            fetched.status == ExtensionResponseStatus.TRANSPORT_FAILURE && fetched.httpStatus == null) throttled = true
                        val shared = fetchId != planned.host.requestId
                        // The guest gets the answer under the id it planned, in the context it planned it in.
                        val response = fetched.copy(requestId = planned.guest.requestId, sourceRole = planned.guest.sourceRole)
                        validateResponse(planned.guest, response, packageInfo.grantedHosts)
                        networkSession?.provenance?.let { provenance ->
                            synchronized(provenance) { provenance.lastOrNull { it.requestId == fetchId } }
                        }?.let { allProvenance += it.copy(requestId = planned.host.requestId) }
                        AppLog.d("host") {
                            "response ${planned.host.requestId} role=${planned.host.sourceRole} status=${response.status} " +
                                "http=${response.httpStatus} chars=${response.bodyUtf8?.length ?: 0} fromCache=$shared " +
                                "finalHost=${AppLog.host(response.finalUrl)}"
                        }
                        val parseStarted = System.nanoTime()
                        val parseInput = ParseInputV1(schemaVersion = 1, context = planned.context, responses = listOf(response))
                        val parsedBytes = executeRuntime(
                            packageInfo,
                            moduleBytes,
                            "parse_responses",
                            ExtensionWireCodec.encodeParseInput(parseInput),
                        )
                        val guestParsed: ParseOutputV1 = ExtensionWireCodec.decodeParseOutput(parsedBytes, parseInput)
                        parseNanos += System.nanoTime() - parseStarted
                        if (planned.host.sourceRole == SourceRole.DIRECT) {
                            val target = planned.context.targets.singleOrNull { it.targetToken == planned.host.targetToken }
                                ?: return@coroutineScope stopFetches(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
                            if (guestParsed.observations.any {
                                    it.providerSeriesKey != target.providerSeriesKey ||
                                        it.sourceSeason != target.sourceSeason ||
                                        it.navigationSeason != target.navigationSeason ||
                                        it.installment != target.installment || it.track != target.track
                                }) {
                                return@coroutineScope stopFetches(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
                            }
                        }
                        val parsed = if (planned.host.requestId == planned.guest.requestId) guestParsed else ParseOutputV1(
                            schemaVersion = guestParsed.schemaVersion,
                            observations = guestParsed.observations.map { it.copy(requestId = planned.host.requestId) },
                            responseReports = guestParsed.responseReports.map { it.copy(requestId = planned.host.requestId) },
                        )
                        AppLog.i("host") {
                            "parsed ${planned.host.requestId}: observations=${parsed.observations.size} reports=" +
                                parsed.responseReports.joinToString { report ->
                                    report.outcome.name + report.diagnostics.joinToString(prefix = "[", postfix = "]") {
                                        // The message is the extension's own detail (which rows it skipped); the host never reads it.
                                        if (it.message == it.code) it.code.take(48) else it.message.take(256)
                                    }
                                }
                        }
                        allObservations += parsed.observations
                        allReports += parsed.responseReports
                        if (allObservations.size > 4096) {
                            return@coroutineScope stopFetches(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
                        }
                    }
                    null
                }
            } finally {
                networkSession?.close()
            }
            if (failure != null) return ExtensionHostResult.Failed(failure)
            AppLog.i("host") {
                "run ${profile.name.lowercase(Locale.ROOT)}: plans=${planContexts.size} requests=${plannedRequests.size} " +
                    "in ${(System.nanoTime() - fetchStarted) / 1_000_000} ms (parse ${parseNanos / 1_000_000} ms)"
            }

            if (allObservations.any { !observationPolicy.allows(packageInfo, it) }) {
                return ExtensionHostResult.Failed(ExtensionHostFailureCode.OBSERVATION_POLICY_REJECTED)
            }
            val completedAt = clock.instant()
            val receipt = ExtensionExecutionReceipt(
                receiptId = UUID.randomUUID().toString(),
                generationId = request.generationId,
                extensionId = packageInfo.extensionId,
                providerId = packageInfo.providerId,
                publisherId = packageInfo.publisherId,
                signingKeyId = packageInfo.signingKeyId,
                trustRootVersion = packageInfo.trustRootVersion,
                packageDigest = packageInfo.packageDigest,
                manifestDigest = packageInfo.manifestDigest,
                moduleDigest = packageInfo.moduleDigest,
                releaseSequence = packageInfo.releaseSequence,
                abiVersion = packageInfo.abiVersion,
                policyVersion = packageInfo.policyVersion,
                runtimeVersion = packageInfo.runtimeVersion,
                startedAt = startedAt.toString(),
                completedAt = completedAt.toString(),
            )
            return ExtensionHostResult.Completed(receipt, allObservations, allReports, allProvenance,
                plannedRequests.associate { it.host.requestId to it.host.sourceRole }, throttled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ExtensionWireException) {
            AppLog.w("host") { "execute failed: wire ${failure.javaClass.simpleName}: ${failure.message}" }
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
        } catch (failure: ExtensionGuestErrorException) {
            AppLog.w("host") { "execute failed: guest error ${failure.message}" }
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.RUNTIME_FAILURE)
        } catch (failure: IllegalArgumentException) {
            AppLog.w("host") { "execute failed: validation ${failure.message}" }
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.HOST_VALIDATION_FAILED)
        } catch (failure: Exception) {
            AppLog.w("host") { "execute failed: ${failure.javaClass.simpleName}: ${failure.message}" }
            return ExtensionHostResult.Failed(ExtensionHostFailureCode.RUNTIME_FAILURE)
        } finally {
            ExtensionExecutionSlot.active.set(false)
        }
    }

    private suspend fun executeRuntime(
        packageInfo: VerifiedExtensionPackage,
        moduleBytes: ByteArray,
        exportName: String,
        input: ByteArray,
    ): ByteArray {
        val limits = when (exportName) {
            "plan_requests" -> PLAN_LIMITS
            "parse_responses" -> PARSE_LIMITS.copy(
                fuel = parseFuelGrants[packageInfo.extensionId] ?: PARSE_LIMITS.fuel)
            else -> throw IllegalArgumentException("export is not allowlisted")
        }
        if (input.size > limits.maxInputBytes) {
            throw ExtensionWireException(ExtensionWireErrorCode.SIZE_LIMIT, "extension input exceeds its execution limit")
        }
        val started = System.nanoTime()
        return when (val result = runtime.execute(
            moduleDigest = packageInfo.moduleDigest,
            moduleBytes = moduleBytes,
            exportName = exportName,
            inputUtf8 = input,
            limits = limits,
        )) {
            is ExtensionRuntimeResult.Success -> result.outputUtf8.also {
                AppLog.d("host") {
                    "$exportName ok in ${(System.nanoTime() - started) / 1_000_000} ms input=${input.size} output=${it.size} " +
                        "fuel=${limits.fuel} deadline=${limits.deadlineMillis}"
                }
                if (it.size > limits.maxOutputBytes) {
                    throw ExtensionWireException(ExtensionWireErrorCode.SIZE_LIMIT, "extension output exceeds its execution limit")
                }
            }
            is ExtensionRuntimeResult.Failure -> {
                AppLog.w("host") {
                    "$exportName failed code=${result.code.name} after ${(System.nanoTime() - started) / 1_000_000} ms " +
                        "input=${input.size} fuel=${limits.fuel} deadline=${limits.deadlineMillis}"
                }
                throw RuntimeException(result.code.name)
            }
        }
    }

    private fun validPackage(
        packageInfo: VerifiedExtensionPackage,
        request: ExtensionRunRequest,
        moduleBytes: ByteArray,
    ): Boolean =
        packageInfo.providerId == request.providerId &&
            packageInfo.releaseSequence > 0 &&
            packageInfo.trustRootVersion > 0 &&
            packageInfo.abiVersion == ABI_VERSION &&
            packageInfo.policyVersion > 0 &&
            packageInfo.publisherId.isNotBlank() &&
            packageInfo.signingKeyId.isNotBlank() &&
            packageInfo.runtimeVersion.isNotBlank() &&
            packageInfo.grantedRoles.containsAll(request.sourceRoles) &&
            moduleBytes.size <= MAX_MODULE_BYTES &&
            isSha256(packageInfo.packageDigest) &&
            isSha256(packageInfo.manifestDigest) &&
            isSha256(packageInfo.moduleDigest) &&
            sha256(moduleBytes) == packageInfo.moduleDigest &&
            request.targets.size <= MAX_TARGETS &&
            request.targets.map { it.targetToken }.distinct().size == request.targets.size

    private fun validateRequestUrl(request: RequestSpec, grantedHosts: Set<String>) {
        require(request.method == ExtensionMethod.GET && request.requestId.isNotBlank())
        require(request.url.toByteArray(Charsets.UTF_8).size <= MAX_URL_BYTES)
        val uri = URI(request.url)
        val host = uri.host ?: throw IllegalArgumentException("request host missing")
        require(uri.scheme == "https" && uri.rawUserInfo == null && uri.rawFragment == null)
        require(uri.port == -1 || uri.port == 443)
        require(host == host.lowercase(Locale.ROOT) && host.matches(DNS_NAME) && !looksLikeIpLiteral(host))
        require(host in grantedHosts)
    }

    private fun validateResponse(request: RequestSpec, response: ResponseEnvelope, grantedHosts: Set<String>) {
        require(response.requestId == request.requestId && response.sourceRole == request.sourceRole)
        if (response.status == ExtensionResponseStatus.OK) {
            require(response.httpStatus != null && response.httpStatus in 200..299)
            val finalUrl = response.finalUrl ?: throw IllegalArgumentException("successful final URL missing")
            validateRequestUrl(request.copy(url = finalUrl), grantedHosts)
            val body = response.bodyUtf8 ?: throw IllegalArgumentException("successful response body missing")
            val bytes = body.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BODY_BYTES && response.sourceHash == sha256(bytes))
        } else {
            require(response.bodyUtf8 == null && response.sourceHash == null)
            response.finalUrl?.let { validateRequestUrl(request.copy(url = it), grantedHosts) }
        }
    }

    /** Canonicalizes only URL syntax covered by host policy; path/query meaning stays exact. */
    private fun normalizeUrl(value: String): String {
        val uri = URI(value).normalize()
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return buildString {
            append("https://")
            append(uri.host.lowercase(Locale.ROOT))
            append(path)
            uri.rawQuery?.let { append('?').append(it) }
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun isSha256(value: String): Boolean = SHA256.matches(value)

    private fun looksLikeIpLiteral(host: String): Boolean =
        ':' in host || host.all { it.isDigit() || it == '.' }

    internal companion object {
        const val ABI_VERSION = 1
        const val MAX_MODULE_BYTES = 8 * 1024 * 1024
        const val MIN_MODULE_BYTES = 8
        const val MAX_URL_BYTES = 2048
        const val MAX_BODY_BYTES = 2 * 1024 * 1024
        /**
         * The host hands every response of one refresh to a single parse call. The measured guest cost of the three AniWorld pages
         * together is about 47 million fuel (calendar 22.5M, recent 22.4M, postponements 2.5M); 25 million trapped on real data.
         * The hard ceiling is twice that. The deadline only bounds the wall clock, which fuel does not: a cold process that
         * starts the runtime while several refreshes run at once took 3.5 s for the plan call (device log, 18:24) and the 2 s
         * deadline failed a run that had done nothing wrong, so it is [DEADLINE_MILLIS].
         */
        const val MAX_PARSE_FUEL_GRANT = 100_000_000L
        const val DEADLINE_MILLIS = 10_000L
        const val MAX_TARGETS = 256
        /** The Direct requests ABI v1 allows in one plan output. */
        const val DIRECT_PER_PLAN = 4
        val PLAN_LIMITS = ExtensionExecutionLimits(
            maxInputBytes = 256 * 1024,
            maxOutputBytes = 64 * 1024,
            memoryBytes = 32 * 1024 * 1024,
            fuel = 10_000_000,
            deadlineMillis = DEADLINE_MILLIS,
        )
        val PARSE_LIMITS = ExtensionExecutionLimits(
            maxInputBytes = 4 * 1024 * 1024,
            maxOutputBytes = 1024 * 1024,
            memoryBytes = 32 * 1024 * 1024,
            fuel = 10_000_000,
            deadlineMillis = DEADLINE_MILLIS,
        )
        val SHA256 = Regex("[0-9a-f]{64}")
        val DNS_NAME = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*")
    }
}

/** Singleton slot prevents multiple coordinator instances from running guests concurrently. */
internal object ExtensionExecutionSlot {
    val active = AtomicBoolean(false)
}

private data class PhysicalRequestKey(val method: ExtensionMethod, val normalizedUrl: String)

/** A failed run does not wait for the fetches still in flight. */
private fun CoroutineScope.stopFetches(code: ExtensionHostFailureCode): ExtensionHostFailureCode {
    coroutineContext.cancelChildren()
    return code
}

/** One planned request: the id the host fetches and reports it under, and what the guest planned in which context. */
private class PlannedRequest(val host: RequestSpec, val guest: RequestSpec, val context: ExtensionContextV1)
