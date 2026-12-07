package com.axiel7.anihyou.release.data.extension

import com.axiel7.anihyou.release.core.extension.CatalogEntryV1
import com.axiel7.anihyou.release.core.log.AppLog
import com.axiel7.anihyou.release.core.navigation.CatalogRefreshResult
import com.axiel7.anihyou.release.core.navigation.NavigationMediaHint
import com.axiel7.anihyou.release.core.navigation.NavigationProvider
import com.axiel7.anihyou.release.core.navigation.ProviderNavigationGateway
import com.axiel7.anihyou.release.core.navigation.SeriesCatalogMatch
import com.axiel7.anihyou.release.core.navigation.SeriesCatalogMatcher
import com.axiel7.anihyou.release.core.source.ExtensionSelectionKey
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * When the provider's full series list is loaded. Automatically once a month at night; after a failed attempt again
 * the next day until it works; on demand (a title not in the list, or the button in the settings) at most every four
 * hours, so neither a run of lookups nor repeated taps ask the provider more often.
 */
object SeriesCatalogRefreshPolicy {
    val AUTOMATIC_INTERVAL: Duration = Duration.ofDays(30)
    val RETRY_AFTER_FAILURE: Duration = Duration.ofDays(1)
    val ON_DEMAND_INTERVAL: Duration = Duration.ofHours(4)

    fun automaticDue(state: SeriesCatalogState, nowMillis: Long): Boolean {
        val attempt = state.lastAttemptAt
        if (attempt != null && nowMillis - attempt < ON_DEMAND_INTERVAL.toMillis()) return false
        if (state.failed && attempt != null) return nowMillis - attempt >= RETRY_AFTER_FAILURE.toMillis()
        val fetched = state.fetchedAt ?: return true
        return nowMillis - fetched >= AUTOMATIC_INTERVAL.toMillis()
    }

    fun onDemandAllowed(state: SeriesCatalogState, nowMillis: Long): Boolean {
        val attempt = state.lastAttemptAt ?: return true
        return nowMillis - attempt >= ON_DEMAND_INTERVAL.toMillis()
    }
}

data class SeriesCatalogState(
    val fetchedAt: Long? = null,
    val lastAttemptAt: Long? = null,
    val failed: Boolean = false,
    val entries: List<CatalogEntryV1> = emptyList(),
)

/** A series kept for one AniList title: found unambiguously in the list, or picked by the user. */
data class SeriesBinding(val key: ExtensionSelectionKey, val mediaId: Int, val seriesKey: String, val byUser: Boolean)

sealed interface SeriesLookup {
    data class Match(val match: SeriesCatalogMatch) : SeriesLookup
    /** No list could be loaded (yet), or the extension cannot provide one. */
    data object Unavailable : SeriesLookup
}

/** The provider's full series list per extension, and the series kept per AniList title, on disk. */
class ProviderSeriesCatalog(
    private val directory: File,
    private val gateway: ProviderNavigationGateway,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val mutex = Mutex()
    private val loaded = HashMap<ExtensionSelectionKey, Pair<SeriesCatalogState, SeriesCatalogMatcher>>()
    private var bindings: List<SeriesBinding>? = null

    suspend fun state(key: ExtensionSelectionKey): SeriesCatalogState = mutex.withLock { load(key).first }

    /**
     * Finds [hint] in the list. A missing list, or a title the list does not have, loads the list again when the
     * on-demand interval allows it; the result of that second look is final.
     */
    suspend fun lookup(provider: NavigationProvider, hint: NavigationMediaHint): SeriesLookup {
        val (state, matcher) = mutex.withLock { load(provider.key) }
        val first = matcher.takeIf { state.entries.isNotEmpty() }?.match(hint)
        if (first != null && first != SeriesCatalogMatch.NotFound) return SeriesLookup.Match(first)
        if (refresh(provider, onDemand = true) != CatalogRefreshResult.REFRESHED)
            return first?.let(SeriesLookup::Match) ?: SeriesLookup.Unavailable
        val (_, fresh) = mutex.withLock { load(provider.key) }
        return SeriesLookup.Match(fresh.match(hint))
    }

    /** The entry for [seriesKey], with the season marks of [hint]; null when the list does not have it. */
    suspend fun describe(key: ExtensionSelectionKey, seriesKey: String, hint: NavigationMediaHint): SeriesCatalogMatch.Found? =
        mutex.withLock { load(key) }.second.describe(seriesKey, hint)

    /** Loads the list when the policy allows it now: on demand (every four hours) or automatically (monthly). */
    suspend fun refresh(provider: NavigationProvider, onDemand: Boolean): CatalogRefreshResult {
        val now = clock.millis()
        // Checking and taking the attempt is one step, so two lookups at once never load the list twice.
        val allowed = mutex.withLock {
            val state = load(provider.key).first
            val due = if (onDemand) SeriesCatalogRefreshPolicy.onDemandAllowed(state, now)
                else SeriesCatalogRefreshPolicy.automaticDue(state, now)
            if (due) save(provider.key, state.copy(lastAttemptAt = now))
            due
        }
        if (!allowed) return CatalogRefreshResult.TOO_SOON
        val started = System.nanoTime()
        val entries = gateway.catalog(provider)
        AppLog.i("navigation") {
            "catalog ${provider.key.providerId}: ${entries?.size ?: "failed"} series in ${(System.nanoTime() - started) / 1_000_000} ms" +
                " (${if (onDemand) "on demand" else "automatic"})"
        }
        return mutex.withLock {
            val current = load(provider.key).first
            if (entries == null) {
                save(provider.key, current.copy(lastAttemptAt = now, failed = true))
                CatalogRefreshResult.FAILED
            } else {
                save(provider.key, SeriesCatalogState(now, now, false, entries))
                CatalogRefreshResult.REFRESHED
            }
        }
    }

    suspend fun binding(key: ExtensionSelectionKey, mediaId: Int): SeriesBinding? = mutex.withLock {
        loadBindings().lastOrNull { it.key == key && it.mediaId == mediaId }
    }

    suspend fun bind(binding: SeriesBinding) = mutex.withLock {
        require(binding.mediaId > 0 && SERIES_KEY.matches(binding.seriesKey))
        val current = loadBindings()
        // A user's pick is never replaced by an automatic one.
        if (!binding.byUser && current.any { it.key == binding.key && it.mediaId == binding.mediaId && it.byUser }) return@withLock
        val next = (current.filterNot { it.key == binding.key && it.mediaId == binding.mediaId } + binding).takeLast(MAX_BINDINGS)
        writeAtomically(File(directory, BINDINGS_FILE), encodeBindings(next))
        bindings = next
    }

    private fun load(key: ExtensionSelectionKey): Pair<SeriesCatalogState, SeriesCatalogMatcher> = loaded.getOrPut(key) {
        val state = runCatching { catalogFile(key).takeIf { it.isFile }?.readBytes()?.let { decodeCatalog(it, key) } }
            .onFailure { AppLog.w("navigation") { "catalog file unreadable: ${it.message}" } }
            .getOrNull() ?: SeriesCatalogState()
        state to SeriesCatalogMatcher(state.entries)
    }

    private fun save(key: ExtensionSelectionKey, state: SeriesCatalogState) {
        writeAtomically(catalogFile(key), encodeCatalog(key, state))
        val previous = loaded[key]
        loaded[key] = state to if (previous != null && previous.first.entries === state.entries) previous.second
            else SeriesCatalogMatcher(state.entries)
    }

    private fun loadBindings(): List<SeriesBinding> = bindings ?: runCatching {
        File(directory, BINDINGS_FILE).takeIf { it.isFile }?.readBytes()?.let(::decodeBindings)
    }.getOrNull().orEmpty().also { bindings = it }

    private fun catalogFile(key: ExtensionSelectionKey): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(listOf(key.sourceId, key.extensionId, key.publisherId, key.providerId).joinToString("\n").toByteArray())
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(directory, "series-catalog-$digest.json")
    }

    private fun keyJson(key: ExtensionSelectionKey) =
        JsonArray(listOf(key.sourceId, key.extensionId, key.publisherId, key.providerId).map(::JsonPrimitive))

    private fun encodeCatalog(key: ExtensionSelectionKey, state: SeriesCatalogState) = buildJsonObject {
        put("schemaVersion", 1)
        put("key", keyJson(key))
        put("fetchedAt", state.fetchedAt?.let(::JsonPrimitive) ?: JsonNull)
        put("lastAttemptAt", state.lastAttemptAt?.let(::JsonPrimitive) ?: JsonNull)
        put("failed", state.failed)
        put("entries", JsonArray(state.entries.map { entry ->
            JsonArray(listOf(JsonPrimitive(entry.providerSeriesKey), JsonPrimitive(entry.title),
                JsonArray(entry.aliases.map(::JsonPrimitive))))
        }))
    }.toString().toByteArray()

    private fun decodeCatalog(bytes: ByteArray, key: ExtensionSelectionKey): SeriesCatalogState? {
        val json = ExtensionWireCodec.parseStrictJson(bytes, MAX_FILE_BYTES).jsonObject
        require(json.getValue("schemaVersion").jsonPrimitive.int == 1)
        if (json.getValue("key") != keyJson(key)) return null
        val entries = json.getValue("entries").jsonArray.also { require(it.size <= NavigationWireCodecV1.MAX_CATALOG_ENTRIES) }
            .map { row ->
                val parts = row.jsonArray
                require(parts.size == 3)
                CatalogEntryV1(parts[0].jsonPrimitive.content.also { require(SERIES_KEY.matches(it)) },
                    parts[1].jsonPrimitive.content, parts[2].jsonArray.map { it.jsonPrimitive.content }.take(24))
            }
        return SeriesCatalogState(json["fetchedAt"]?.jsonPrimitive?.longOrNull, json["lastAttemptAt"]?.jsonPrimitive?.longOrNull,
            json["failed"]?.jsonPrimitive?.boolean ?: false, entries)
    }

    private fun encodeBindings(values: List<SeriesBinding>) = buildJsonObject {
        put("schemaVersion", 1)
        put("bindings", JsonArray(values.map { binding ->
            buildJsonObject {
                put("key", keyJson(binding.key)); put("mediaId", binding.mediaId)
                put("seriesKey", binding.seriesKey); put("byUser", binding.byUser)
            }
        }))
    }.toString().toByteArray()

    private fun decodeBindings(bytes: ByteArray): List<SeriesBinding> {
        val json = ExtensionWireCodec.parseStrictJson(bytes, MAX_FILE_BYTES).jsonObject
        require(json.getValue("schemaVersion").jsonPrimitive.int == 1)
        return json.getValue("bindings").jsonArray.also { require(it.size <= MAX_BINDINGS) }.map { value ->
            val binding = value.jsonObject
            val key = binding.getValue("key").jsonArray.map { it.jsonPrimitive.content }
            require(key.size == 4)
            SeriesBinding(ExtensionSelectionKey(key[0], key[1], key[2], key[3]), binding.getValue("mediaId").jsonPrimitive.int,
                binding.getValue("seriesKey").jsonPrimitive.content.also { require(SERIES_KEY.matches(it)) },
                binding.getValue("byUser").jsonPrimitive.boolean)
        }
    }

    private fun writeAtomically(file: File, bytes: ByteArray) {
        require(bytes.size <= MAX_FILE_BYTES)
        require(directory.isDirectory || directory.mkdirs())
        val temporary = File(directory, "${file.name}.next")
        FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        const val BINDINGS_FILE = "series-bindings.json"
        const val MAX_BINDINGS = 4096
        const val MAX_FILE_BYTES = 4 * 1024 * 1024
        val SERIES_KEY = Regex("[a-z0-9](?:[a-z0-9-]{0,126}[a-z0-9])?")
    }
}
