package io.peekandpoke.ultra.vault.hooks

import io.peekandpoke.ultra.vault.Repository
import kotlin.reflect.KClass

/**
 * Contributes marker-to-hook pairs to the repository hook check (`Database.validateHooks`).
 *
 * Every implementation registered in the kontainer joins the check. Register it as a singleton without constructor
 * dependencies, e.g. `singleton(MyHookMarkers::class)`.
 */
interface HookMarkers {
    /** The pairs this contributor adds. */
    val pairs: List<HookMarkerPair>
}

/**
 * A marker interface and the hook every repository storing it must mount.
 *
 * @param marker The marker interface, e.g. [Timestamped]. A stored type implementing it directly or through any
 *   super type counts.
 * @param hookName How messages name the hook, e.g. "TimestampedHook".
 * @param isHook Recognises the hook among the hooks mounted on a repository.
 */
class HookMarkerPair(
    val marker: KClass<*>,
    val hookName: String,
    val isHook: (Repository.Hooks.Hook<*>) -> Boolean,
)

/** The pairs vault ships: [Timestamped] with [TimestampedHook], [TimestampedMillis] with [TimestampedMillisHook]. */
class VaultHookMarkers : HookMarkers {
    override val pairs: List<HookMarkerPair> = listOf(
        TimestampedHook.markerPair,
        TimestampedMillisHook.markerPair,
    )
}
