package io.peekandpoke.ultra.vault

import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Decides how repository after-save / after-delete hooks are executed.
 *
 * Hooks themselves are plain `suspend` functions. This service only decides whether the caller
 * awaits them ([Inline]) or whether they are launched and the caller returns immediately
 * ([DeferredVaultHookScope]).
 *
 * Both implementations treat hook failures the same way: they are contained and logged, never
 * propagated — including a hook that raises a `CancellationException` of its own, e.g. from its own
 * `withTimeout`. After-save hooks run when the write has already been committed, so failing the
 * repository call would report a failure for an operation that actually succeeded, and a deferred
 * hook has no caller left to propagate to. Hooks are therefore responsible for handling their own
 * errors.
 *
 * The one thing that does propagate is cancellation of the surrounding coroutine itself, which stays
 * cooperative.
 *
 * Both also bound hooks that trigger hooks, e.g. an after-save hook that saves into its own or another
 * repository: past the depth limit the hook is skipped and an ERROR is logged, the write still succeeds.
 * The depth travels in the hook's coroutine context, so work a hook hands off outside its own coroutine
 * (another scope, an injected application scope, a background job, `runBlocking`) starts again at depth 1
 * and is not bounded.
 *
 * Implementations must bound the depth themselves; only [Inline] and [DeferredVaultHookScope] do.
 *
 * The hooks one write fires for one entity run in order. Deferred hooks of different writes, including the entities
 * of one batch insert, are launched independently and may run in any order or at the same time.
 *
 * A deferred hook keeps using the repository, driver, codec and entity cache of the request that fired it after that
 * request has finished, and records its queries into that request's profiler.
 */
interface VaultHookScope {

    companion object {
        /** How deep hooks may trigger hooks before one is skipped. The default of `VaultConfig.maxHookDepth`. */
        const val DEFAULT_MAX_HOOK_DEPTH = 5
    }

    /**
     * Runs [block], which describes itself as [description] for error reporting.
     *
     * Implementations may await [block] or launch it, so callers must not rely on [block] having
     * completed when this function returns. Failures never reach the caller — see the note on
     * [VaultHookScope]. A failing [block] throws a [VaultException] (from the hooks it runs), which is
     * not an `Exception`: an implementation must catch [Throwable] to contain it.
     */
    suspend fun runHook(description: String, block: suspend () -> Unit)

    /**
     * Awaits the hooks, so the repository operation does not return until they are done.
     *
     * This is the default for directly constructed drivers, and keeps tests deterministic.
     *
     * @param maxHookDepth how deep hooks may trigger hooks before one is skipped
     */
    class Inline(
        private val log: Log = FallbackLog,
        private val maxHookDepth: Int = DEFAULT_MAX_HOOK_DEPTH,
    ) : VaultHookScope {

        init {
            requireValidMaxHookDepth(maxHookDepth)
        }

        override suspend fun runHook(description: String, block: suspend () -> Unit) {
            val next = nextHookDepth(description = description, log = log, maxHookDepth = maxHookDepth) ?: return

            runHookInline(description = description, log = log, depth = next, block = block)
        }
    }
}

/**
 * Runs hooks without blocking the repository operation that triggered them.
 *
 * The scope is bound late via [bind], because the Ktor `Application` this is rooted in does not
 * exist yet when the kontainer is built. Until [bind] is called, hooks run inline, so nothing is
 * silently dropped during startup, in CLI commands or in fixtures — none of which ever reach the
 * application lifecycle.
 *
 * IMPORTANT: this must stay free of constructor dependencies. Depending on a service that is
 * (transitively) dynamic makes the kontainer treat this as semi-dynamic, which yields one instance
 * per kontainer — and since every request builds its own kontainer, [bind] would then never be
 * visible to any request. That is why [Log] is supplied to [bind] instead of being injected.
 *
 * For work that must survive a restart prefer a durable queue such as funktor's `BackgroundJobs`:
 * hooks launched here are cancelled when the application shuts down.
 *
 * @param maxHookDepth how deep hooks may trigger hooks before one is skipped; a plain value, so no dependency
 */
class DeferredVaultHookScope(
    private val maxHookDepth: Int = VaultHookScope.DEFAULT_MAX_HOOK_DEPTH,
) : VaultHookScope {

    init {
        requireValidMaxHookDepth(maxHookDepth)
    }

    @Volatile
    private var scope: CoroutineScope? = null

    @Volatile
    private var log: Log = FallbackLog

    /**
     * Binds the [scope] that hooks are launched in, typically the Ktor `Application`, and the
     * [log] that hook failures are reported to.
     *
     * Rooting in the application's scope means in-flight hooks are cancelled on shutdown instead
     * of outliving the process teardown.
     */
    fun bind(scope: CoroutineScope, log: Log) {
        // The log is published first, so a reader that observes the scope also observes the log
        this.log = log
        this.scope = scope
    }

    @OptIn(DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC
    override suspend fun runHook(description: String, block: suspend () -> Unit) {
        val next = nextHookDepth(description = description, log = log, maxHookDepth = maxHookDepth) ?: return

        val bound = scope

        // Launching into a cancelled scope would produce an already-cancelled coroutine, so the
        // hook would never run and nothing would be logged. Running inline is the lesser evil.
        if (bound == null || !bound.isActive) {
            runHookInline(description = description, log = log, depth = next, block = block)
            return
        }

        // The launched coroutine derives its context from the bound scope, not from the caller, so the
        // depth has to be re-attached here, or every deferred hop would start again at depth 1.
        // No Job is passed here on purpose: an explicit Job in the context would replace the
        // parent and detach the hook from the application's job tree, forfeiting cancellation on
        // shutdown. Failures are contained by runHookContained instead of by a SupervisorJob.
        // ATOMIC: a scope cancelled after the isActive check above would otherwise drop the hook before it starts,
        // without a log. Started, it enters runHookContained, which logs the cancellation and rethrows it.
        bound.launch(Dispatchers.IO + next, start = CoroutineStart.ATOMIC) {
            runHookContained(description = description, log = log, block = block)
        }
    }
}

/**
 * How deep the running hook sits in a chain of hooks that trigger hooks; 1 for a hook fired by a plain write.
 *
 * Carried in the coroutine context, so it follows nested repository calls in the hook body.
 */
internal class HookDepth(val depth: Int) : AbstractCoroutineContextElement(HookDepth) {
    companion object Key : CoroutineContext.Key<HookDepth>

    /** The depth of a hook fired from within this one. */
    fun next(): HookDepth = HookDepth(depth + 1)
}

/** Fails for a limit below 1, which would skip every hook. */
internal fun requireValidMaxHookDepth(maxHookDepth: Int) {
    require(maxHookDepth >= 1) { "maxHookDepth must be at least 1, but was $maxHookDepth" }
}

/**
 * The depth for a hook fired from the current coroutine, or null when it would exceed [maxHookDepth].
 *
 * Null means: skip the hook. That is logged here as an ERROR, never thrown, so the write that fired it succeeds.
 */
internal suspend fun nextHookDepth(description: String, log: Log, maxHookDepth: Int): HookDepth? {
    val next = currentCoroutineContext()[HookDepth]?.next() ?: HookDepth(1)

    if (next.depth > maxHookDepth) {
        log.error(
            "Vault hook '$description' skipped: hook depth ${next.depth} exceeds the limit of $maxHookDepth. " +
            "Hooks keep triggering hooks, e.g. an after-save hook that saves into its own repository."
        )
        return null
    }

    return next
}

/**
 * Runs [block] on the caller's coroutine with [depth] visible to it, contained like [runHookContained].
 */
internal suspend fun runHookInline(description: String, log: Log, depth: HookDepth, block: suspend () -> Unit) {
    // withContext inside the containment, so a caller cancelled before the hook started is logged like one
    // cancelled while it ran
    runHookContained(description = description, log = log) {
        var fromBlock: CancellationException? = null

        try {
            withContext(depth) {
                try {
                    block()
                } catch (e: CancellationException) {
                    fromBlock = e
                    throw e
                }
            }
        } catch (e: CancellationException) {
            // withContext rethrows its own job's cancellation, not the block's: only the block's carries the hook
            // failures suppressed into it, so that one goes on to be logged
            throw fromBlock ?: e
        }
    }
}

/**
 * Runs [block] so that no failure escapes to the caller, reporting problems to [log].
 */
internal suspend fun runHookContained(description: String, log: Log, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        // A CancellationException does not by itself mean the caller was cancelled: a hook that
        // wraps its own work in withTimeout raises one too. Only the state of the surrounding
        // coroutine tells the two apart, and only a genuine cancellation may be rethrown.
        if (currentCoroutineContext().isActive) {
            log.error("Vault hook '$description' failed", e)
        } else {
            // Typically an application shutdown. Logged so the dropped work is observable instead
            // of vanishing silently, then rethrown to keep cancellation cooperative. With the error: a hook that
            // failed before the cancellation is suppressed in it.
            log.log(LogLevel.WARNING, "Vault hook '$description' was cancelled before it completed", e)
            throw e
        }
    } catch (e: Throwable) {
        log.error("Vault hook '$description' failed", e)
    }
}

/**
 * Used when no [Log] has been supplied, i.e. for directly constructed drivers and in tests.
 *
 * Deliberately not [io.peekandpoke.ultra.log.NullLog]: a hook failure that is neither propagated
 * nor logged would be invisible, which is the exact problem this whole area set out to fix.
 */
internal object FallbackLog : Log {
    override fun log(level: LogLevel, message: String, error: Throwable?) {
        System.err.println("[$level] $message")
        error?.printStackTrace()
    }
}
