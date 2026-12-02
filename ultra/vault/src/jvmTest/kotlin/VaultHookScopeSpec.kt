package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.log.NullLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class VaultHookScopeSpec : StringSpec({

    class RecordingLog : Log {
        val messages = mutableListOf<String>()

        override fun log(level: LogLevel, message: String, error: Throwable?) {
            // the error arrives alongside the message now, rather than folded into it
            val rendered = "$level: $message" + (error?.let { " <${it::class.simpleName}>" } ?: "")
            synchronized(messages) { messages.add(rendered) }
        }

        fun snapshot(): List<String> = synchronized(messages) { messages.toList() }
    }

    // Inline //////////////////////////////////////////////////////////////////////////////////////

    "Inline awaits the hook before returning" {
        var ran = false

        VaultHookScope.Inline().runHook("test") { ran = true }

        ran shouldBe true
    }

    "Inline contains and logs hook exceptions instead of failing the repository call" {
        val log = RecordingLog()

        val thrown = runCatching {
            VaultHookScope.Inline(log).runHook("failing-hook") { error("hook blew up") }
        }.exceptionOrNull()

        // The write has already been committed at this point, so failing the caller would report
        // a failure for an operation that actually succeeded
        thrown shouldBe null
        log.snapshot().single().contains("failing-hook") shouldBe true
    }

    "Inline contains a CancellationException the hook raised itself" {
        val log = RecordingLog()

        val thrown = runCatching {
            VaultHookScope.Inline(log).runHook("test") { throw CancellationException("hook gave up") }
        }.exceptionOrNull()

        // Nothing cancelled the caller, so this is the hook failing — an after-save hook must not
        // fail a write that already committed, whatever exception type it picks
        thrown shouldBe null
        log.snapshot().single().contains("test") shouldBe true
    }

    "Inline contains a hook that times itself out" {
        val log = RecordingLog()

        val thrown = runCatching {
            VaultHookScope.Inline(log).runHook("test") {
                withTimeout(20.milliseconds) { delay(10.seconds) }
            }
        }.exceptionOrNull()

        // withTimeout raises a CancellationException, but only the hook's own scope was cancelled
        thrown shouldBe null
    }

    "Inline still propagates cancellation of the surrounding coroutine" {
        val log = RecordingLog()
        val scope = CoroutineScope(SupervisorJob())
        val entered = CompletableDeferred<Unit>()
        var escaped: Throwable? = null

        val job = scope.launch {
            try {
                VaultHookScope.Inline(log).runHook("test") {
                    entered.complete(Unit)
                    delay(10.seconds)
                }
            } catch (e: Throwable) {
                escaped = e
            }
        }

        entered.await()
        job.cancelAndJoin()

        // Containing this would break cooperative cancellation of the caller
        (escaped is CancellationException) shouldBe true
    }

    // Deferred, before binding ////////////////////////////////////////////////////////////////////

    "Deferred runs hooks inline while no scope is bound" {
        var ran = false

        DeferredVaultHookScope().runHook("test") { ran = true }

        // Nothing is silently dropped during startup, in CLI commands or in fixtures
        ran shouldBe true
    }

    "Deferred runs hooks inline again once the bound scope is no longer active" {
        val job = SupervisorJob()
        val subject = DeferredVaultHookScope().apply { bind(CoroutineScope(job), NullLog) }

        job.cancelAndJoin()

        var ran = false
        // Launching into a cancelled scope would drop the hook without ever logging it
        subject.runHook("test") { ran = true }

        ran shouldBe true
    }

    // Deferred, after binding /////////////////////////////////////////////////////////////////////

    "Deferred returns to the caller before the hook has finished" {
        val job = SupervisorJob()
        val subject = DeferredVaultHookScope().apply { bind(CoroutineScope(job), NullLog) }

        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var hookFinished = false

        subject.runHook("test") {
            started.complete(Unit)
            release.await()
            hookFinished = true
        }

        // The hook is still parked here, so returning proves the caller did not await it.
        // An inline implementation would have deadlocked on release.await() above.
        withTimeout(5.seconds) { started.await() }
        hookFinished shouldBe false

        release.complete(Unit)
        job.cancelAndJoin()
    }

    "Deferred contains and logs a failing hook instead of failing the scope" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val subject = DeferredVaultHookScope().apply { bind(CoroutineScope(job), log) }

        subject.runHook("failing-hook") { error("hook blew up") }

        withTimeout(5.seconds) {
            while (log.snapshot().isEmpty()) {
                delay(10)
            }
        }

        log.snapshot().single().contains("failing-hook") shouldBe true

        // A failing hook must not take the surrounding scope down with it
        job.isActive shouldBe true

        job.cancelAndJoin()
    }

    "Deferred hooks are actually cancelled when the bound scope is cancelled" {
        val job = SupervisorJob()
        val subject = DeferredVaultHookScope().apply { bind(CoroutineScope(job), NullLog) }

        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()

        subject.runHook("test") {
            try {
                started.complete(Unit)
                CompletableDeferred<Unit>().await() // never completes on its own
            } catch (e: CancellationException) {
                // Record cancellation positively — asserting "never completed" would also hold
                // for a hook that simply leaked and stayed suspended forever
                cancelled.complete(Unit)
                throw e
            }
        }

        withTimeout(5.seconds) { started.await() }

        job.cancelAndJoin()

        withTimeout(5.seconds) { cancelled.await() }
    }

    "Deferred logs a hook whose scope was cancelled between the activity check and the launch" {
        val log = RecordingLog()
        val live = Job()
        val dead = Job().apply { cancel() }
        val reads = AtomicInteger(0)
        // The isActive check reads the context first and sees the live job; the launch reads it next and gets the
        // cancelled one: the race, made deterministic
        val racing = object : CoroutineScope {
            override val coroutineContext: CoroutineContext
                get() = if (reads.getAndIncrement() == 0) live else dead
        }
        val subject = DeferredVaultHookScope().apply { bind(racing, log) }

        subject.runHook("raced-hook") { delay(1) }

        // A coroutine launched into a cancelled job never starts unless it is started ATOMIC: the hook would vanish
        withTimeout(5.seconds) {
            while (log.snapshot().isEmpty()) {
                delay(10)
            }
        }

        log.snapshot().single() shouldStartWith "WARNING: Vault hook 'raced-hook' was cancelled before it completed"

        live.cancel()
    }

    // Depth guard: hooks that trigger hooks (ULTRA-00060) /////////////////////////////////////////

    // A regressed guard must fail these tests, never hang or overflow CI: every chain stops here
    val saveCap = 200

    /** Stands in for a repository: counts its saves and hands its after-save hook to [scope]. */
    class FakeRepo(val name: String, private val scope: VaultHookScope) {
        val saves = AtomicInteger(0)
        var onAfterSave: suspend () -> Unit = {}

        suspend fun save() {
            if (saves.incrementAndGet() >= saveCap) return
            scope.runHook("$name.onAfterSave") { onAfterSave() }
        }
    }

    fun RecordingLog.errors() = snapshot().filter { it.startsWith("ERROR") }

    /** Waits until the guard logged, or a runaway chain hit [saveCap]. */
    suspend fun awaitGuardOrCap(log: RecordingLog, vararg repos: FakeRepo) {
        withTimeout(10.seconds) {
            while (log.errors().isEmpty() && repos.sumOf { it.saves.get() } < saveCap) {
                delay(10)
            }
        }
    }

    "Inline: a hook that re-saves its own entity stops at the depth limit" {
        val log = RecordingLog()
        val repo = FakeRepo("a", VaultHookScope.Inline(log))
        repo.onAfterSave = { repo.save() }

        val thrown = runCatching { withTimeout(10.seconds) { repo.save() } }.exceptionOrNull()

        // The originating save succeeds; the hook ran 5 times, each saving once
        thrown shouldBe null
        repo.saves.get() shouldBe 6

        // Skipped and logged, not thrown: one ERROR, no exception attached
        val error = log.errors().single()
        error shouldContain "a.onAfterSave"
        error shouldContain "skipped"
        error shouldContain "depth 6"
        error shouldContain "limit of 5"
        error shouldNotContain "<"
    }

    "Deferred: a hook that re-saves its own entity stops at the depth limit" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val repo = FakeRepo("a", DeferredVaultHookScope().apply { bind(CoroutineScope(job), log) })
        repo.onAfterSave = { repo.save() }

        val thrown = runCatching { repo.save() }.exceptionOrNull()
        awaitGuardOrCap(log, repo)

        // Each hop is a fresh coroutine in the bound scope. Without the depth carried into it
        // explicitly, every hop starts again at depth 1 and the chain runs into saveCap.
        thrown shouldBe null
        repo.saves.get() shouldBe 6

        val error = log.errors().single()
        error shouldContain "a.onAfterSave"
        error shouldContain "skipped"
        error shouldContain "depth 6"
        error shouldContain "limit of 5"
        error shouldNotContain "<"

        // A tripped guard must not take the application scope down
        job.isActive shouldBe true
        job.cancelAndJoin()
    }

    "Inline: mutual recursion across two repositories stops at the depth limit" {
        val log = RecordingLog()
        val scope = VaultHookScope.Inline(log)
        val a = FakeRepo("a", scope)
        val b = FakeRepo("b", scope)
        a.onAfterSave = { b.save() }
        b.onAfterSave = { a.save() }

        withTimeout(10.seconds) { a.save() }

        // a -> b -> a -> b -> a -> b, and b's sixth-level hook is skipped
        a.saves.get() shouldBe 3
        b.saves.get() shouldBe 3
        log.errors().single() shouldContain "b.onAfterSave"
    }

    "Deferred: mutual recursion across two repositories stops at the depth limit" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val scope = DeferredVaultHookScope().apply { bind(CoroutineScope(job), log) }
        val a = FakeRepo("a", scope)
        val b = FakeRepo("b", scope)
        a.onAfterSave = { b.save() }
        b.onAfterSave = { a.save() }

        a.save()
        awaitGuardOrCap(log, a, b)

        a.saves.get() shouldBe 3
        b.saves.get() shouldBe 3
        log.errors().single() shouldContain "b.onAfterSave"

        job.cancelAndJoin()
    }

    "Inline: a legitimate 3-deep chain is not blocked" {
        val log = RecordingLog()
        val scope = VaultHookScope.Inline(log)
        val order = FakeRepo("order", scope)
        val customer = FakeRepo("customer", scope)
        val search = FakeRepo("search", scope)
        var indexed = false
        // save order -> denormalise into customer -> customer re-indexes -> index hook runs
        order.onAfterSave = { customer.save() }
        customer.onAfterSave = { search.save() }
        search.onAfterSave = { indexed = true }

        withTimeout(10.seconds) { order.save() }

        indexed shouldBe true
        log.errors() shouldBe emptyList()
    }

    "Deferred: a legitimate 3-deep chain is not blocked" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val scope = DeferredVaultHookScope().apply { bind(CoroutineScope(job), log) }
        val order = FakeRepo("order", scope)
        val customer = FakeRepo("customer", scope)
        val search = FakeRepo("search", scope)
        val indexed = CompletableDeferred<Unit>()
        order.onAfterSave = { customer.save() }
        customer.onAfterSave = { search.save() }
        search.onAfterSave = { indexed.complete(Unit) }

        order.save()

        withTimeout(10.seconds) { indexed.await() }
        log.errors() shouldBe emptyList()

        job.cancelAndJoin()
    }

    "Deferred carries the depth into the launched hook" {
        val job = SupervisorJob()
        val scope = DeferredVaultHookScope().apply { bind(CoroutineScope(job), NullLog) }
        val seen = CompletableDeferred<List<Int?>>()

        // The launched coroutine does not inherit the caller's context: the depth must be re-attached
        scope.runHook("outer") {
            val outer = currentCoroutineContext()[HookDepth]?.depth
            scope.runHook("inner") {
                seen.complete(listOf(outer, currentCoroutineContext()[HookDepth]?.depth))
            }
        }

        withTimeout(10.seconds) { seen.await() } shouldBe listOf(1, 2)

        job.cancelAndJoin()
    }

    "Inline makes the depth visible to the hook body" {
        val seen = mutableListOf<Int?>()
        val scope = VaultHookScope.Inline()

        scope.runHook("outer") {
            seen.add(currentCoroutineContext()[HookDepth]?.depth)
            scope.runHook("inner") { seen.add(currentCoroutineContext()[HookDepth]?.depth) }
        }

        seen shouldBe listOf(1, 2)
    }

    "Inline honours a configured limit" {
        val log = RecordingLog()
        val repo = FakeRepo("a", VaultHookScope.Inline(log, maxHookDepth = 2))
        repo.onAfterSave = { repo.save() }

        withTimeout(10.seconds) { repo.save() }

        repo.saves.get() shouldBe 3
        log.errors().single() shouldContain "depth 3 exceeds the limit of 2"
    }

    "Deferred honours a configured limit" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val repo = FakeRepo("a", DeferredVaultHookScope(maxHookDepth = 2).apply { bind(CoroutineScope(job), log) })
        repo.onAfterSave = { repo.save() }

        repo.save()
        awaitGuardOrCap(log, repo)

        repo.saves.get() shouldBe 3
        log.errors().single() shouldContain "depth 3 exceeds the limit of 2"

        job.cancelAndJoin()
    }

    "Inline: a chain exactly as deep as the limit still runs its last hook" {
        val log = RecordingLog()
        val scope = VaultHookScope.Inline(log, maxHookDepth = 3)
        val order = FakeRepo("order", scope)
        val customer = FakeRepo("customer", scope)
        val search = FakeRepo("search", scope)
        var indexed = false
        order.onAfterSave = { customer.save() }
        customer.onAfterSave = { search.save() }
        search.onAfterSave = { indexed = true }

        withTimeout(10.seconds) { order.save() }

        indexed shouldBe true
        log.errors() shouldBe emptyList()
    }

    "Deferred: a chain exactly as deep as the limit still runs its last hook" {
        val log = RecordingLog()
        val job = SupervisorJob()
        val scope = DeferredVaultHookScope(maxHookDepth = 3).apply { bind(CoroutineScope(job), log) }
        val order = FakeRepo("order", scope)
        val customer = FakeRepo("customer", scope)
        val search = FakeRepo("search", scope)
        val indexed = CompletableDeferred<Unit>()
        order.onAfterSave = { customer.save() }
        customer.onAfterSave = { search.save() }
        search.onAfterSave = { indexed.complete(Unit) }

        order.save()

        withTimeout(10.seconds) { indexed.await() }
        log.errors() shouldBe emptyList()

        job.cancelAndJoin()
    }

    "A limit below 1 is rejected" {
        shouldThrow<IllegalArgumentException> { VaultHookScope.Inline(maxHookDepth = 0) }
        shouldThrow<IllegalArgumentException> { DeferredVaultHookScope(maxHookDepth = 0) }
    }
})
