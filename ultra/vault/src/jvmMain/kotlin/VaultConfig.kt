package io.peekandpoke.ultra.vault

/**
 * Settings for the [Ultra_Vault] kontainer module.
 *
 * @param profile Records timings and variables for every query. Off by default, as it keeps one
 *   entry per query alive for the lifetime of the request's `QueryProfiler`.
 * @param explain Additionally asks the database to explain each query. Only takes effect when
 *   [profile] is on — otherwise the module installs the null profiler, which ignores it.
 * @param maxHookDepth How deep after-save / after-delete hooks may trigger further hooks, e.g. a hook that
 *   saves into a repository that has hooks of its own. Past it the hook is skipped and an ERROR logged.
 */
data class VaultConfig(
    val profile: Boolean = false,
    val explain: Boolean = false,
    val maxHookDepth: Int = VaultHookScope.DEFAULT_MAX_HOOK_DEPTH,
) {
    init {
        requireValidMaxHookDepth(maxHookDepth)
    }

    companion object {
        /** Profiling and explaining off, the default hook depth limit. */
        val default = VaultConfig()
    }
}
