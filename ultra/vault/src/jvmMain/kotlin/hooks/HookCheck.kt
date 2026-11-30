package io.peekandpoke.ultra.vault.hooks

import io.peekandpoke.ultra.vault.Repository
import kotlin.reflect.KClass
import kotlin.reflect.full.isSubclassOf

/**
 * The result of `Database.validateHooks`.
 *
 * @param errors A marker on the stored type without its hook mounted. An app must not start with any.
 * @param warnings A hook mounted on a repository whose stored type lacks the marker, or a stored type with a marker
 *   on a repository that does not expose its hooks, so the hook cannot be verified.
 * @param skipped Repositories that could not be inspected and store no marker: no exposed hooks, or a stored type
 *   that is not a class.
 */
class HookCheckReport(
    val errors: List<String>,
    val warnings: List<String>,
    val skipped: List<String>,
)

/** Checks the stored type of each repository against marker-to-hook pairs. */
object HookCheck {

    /**
     * Checks every repository in [repositories] against every pair in [pairs].
     *
     * Only the stored type itself is checked, including its super types; polymorphic children are not.
     */
    fun check(repositories: List<Repository<*>>, pairs: List<HookMarkerPair>): HookCheckReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val distinctPairs = pairs.distinct()

        for (repo in repositories) {
            val label = "Repository '${repo.name}' (${repo::class.qualifiedName})"
            val hooks = repo.getHooks()
            val storedClass = repo.storedType.type.classifier as? KClass<*>

            if (storedClass == null) {
                skipped.add("$label stores ${repo.storedType.type}, which is not a class")
                continue
            }

            if (hooks == null) {
                // Nothing to verify against: a warning when the stored type carries a marker, else a plain skip
                val unverifiable = distinctPairs.filter { storedClass.isSubclassOf(it.marker) }

                if (unverifiable.isEmpty()) {
                    skipped.add("$label does not expose its hooks")
                }

                unverifiable.forEach { pair ->
                    warnings.add(
                        "$label stores ${storedClass.qualifiedName} (${pair.marker.simpleName}) but does not expose " +
                                "its hooks; cannot verify ${pair.hookName}."
                    )
                }

                continue
            }

            val mounted = hooks.onBeforeSave + hooks.onAfterSave + hooks.onAfterDelete
            val storedName = storedClass.qualifiedName

            for (pair in distinctPairs) {
                val hasMarker = storedClass.isSubclassOf(pair.marker)
                val hasHook = mounted.any { pair.isHook(it) }
                val markerName = pair.marker.simpleName

                when {
                    hasMarker && !hasHook -> errors.add(
                        "$label stores $storedName, which implements $markerName, but ${pair.hookName} is not " +
                                "mounted, so it never runs. Mount ${pair.hookName} in the repository's hooks."
                    )

                    !hasMarker && hasHook -> warnings.add(
                        "$label mounts ${pair.hookName}, but its stored type $storedName does not implement " +
                                "$markerName."
                    )
                }
            }
        }

        return HookCheckReport(errors = errors, warnings = warnings, skipped = skipped)
    }
}
