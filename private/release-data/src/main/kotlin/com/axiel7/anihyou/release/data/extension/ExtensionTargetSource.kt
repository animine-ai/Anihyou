package com.axiel7.anihyou.release.data.extension

import com.axiel7.anihyou.release.core.extension.ExtensionTargetV1

/** Host-owned target identity retained beside the provider-neutral protocol value. */
data class ExtensionAcquisitionTarget(
    val target: ExtensionTargetV1,
    val canonicalKey: String,
)

/**
 * What the caller knows that the selection of the few exact targets of one run needs: the tracks the user wants (a target
 * of another track would take a place and then be dropped) and when each exact target was last asked, so the places
 * rotate through every open target instead of going to the same oldest ones again and again.
 */
class ExtensionTargetSelectionHints(
    /** The track names a target may have; null allows every track. */
    val tracks: Set<String>? = null,
    /** Exact targets (a page can carry a sub and a dub target) one run may ask: 4 stable, 16 in speed mode. */
    val exactTargetLimit: Int = 4,
    /** When each canonical key was last asked; a key that is missing was never asked. */
    val lastAsked: suspend (Collection<String>) -> Map<String, java.time.Instant> = { emptyMap() },
)

fun interface ExtensionTargetSource {
    suspend fun targets(): List<ExtensionAcquisitionTarget>

    /** The targets of one run, chosen with [hints]; a source that cannot use them returns its plain [targets]. */
    suspend fun targets(hints: ExtensionTargetSelectionHints): List<ExtensionAcquisitionTarget> =
        targets().filter { hints.tracks == null || it.target.track.name in hints.tracks }
}
