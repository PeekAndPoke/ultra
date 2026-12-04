package io.peekandpoke.funktor.core.lifecycle

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.ExecutionOrder
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.OnAppStarted
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.OnAppStarting
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import java.util.concurrent.atomic.AtomicInteger

/** ULTRA-00379: start-up checks report into [AppStartFindings]; one gate after every OnAppStarting hook stops the start. */
class AppStartFindingsSpec : StringSpec({

    /** A hook at [order] that runs [block] with the findings. */
    fun hook(order: ExecutionOrder, block: suspend () -> Unit) = object : OnAppStarting {
        override val executionOrder get() = order
        override suspend fun onAppStarting(application: Application) = block()
    }

    /** A kontainer with [findings] and the given hooks. */
    fun kontainerWith(
        findings: AppStartFindings,
        starting: List<OnAppStarting>,
        started: List<OnAppStarted> = emptyList(),
    ): Kontainer = kontainer {
        instance(findings)
        singleton(AppLifeCycleHooks::class) {
            AppLifeCycleHooks(
                onAppStarting = starting,
                onAppStarted = started,
                onAppStopPreparing = emptyList(),
                onAppStopping = emptyList(),
                onAppStopped = emptyList(),
            )
        }
    }.create()

    fun countingStarted(counter: AtomicInteger) = object : OnAppStarted {
        override suspend fun onAppStarted(application: Application) {
            counter.incrementAndGet()
        }
    }

    "every error of every hook is listed in ONE AppStartException, after the last hook, before anything else runs" {
        val findings = AppStartFindings()
        val lastHookRan = AtomicInteger(0)
        val started = AtomicInteger(0)
        val moduleCodeRan = AtomicInteger(0)

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.Early) { findings.error("Alpha", "the first problem") },
                hook(ExecutionOrder.Normal) { findings.error("Beta", "the second problem\nwith a second line") },
                hook(ExecutionOrder.ExtremelyLate) {
                    lastHookRan.incrementAndGet()
                    findings.warning("Gamma", "only a warning")
                },
            ),
            started = listOf(countingStarted(started)),
        )

        val thrown = shouldThrow<AppStartException> {
            testApplication {
                application {
                    setupLifecycle(k)
                    // Stands in for the app's module code: routing, servers, workers
                    moduleCodeRan.incrementAndGet()
                }
                startApplication()
            }
        }

        thrown.message shouldBe "The app cannot start, 2 error(s) found at start:\n" +
                "  - [Alpha] the first problem\n" +
                "  - [Beta] the second problem\n" +
                "    with a second line"
        thrown.message shouldNotContain "only a warning"

        withClue("the last hook ran") { lastHookRan.get() shouldBe 1 }
        withClue("the module code after the lifecycle did not run") { moduleCodeRan.get() shouldBe 0 }
        withClue("no OnAppStarted hook ran") { started.get() shouldBe 0 }
    }

    "a start with warnings only starts, and its OnAppStarted hooks run" {
        val findings = AppStartFindings()
        val started = AtomicInteger(0)

        val k = kontainerWith(
            findings = findings,
            starting = listOf(hook(ExecutionOrder.Normal) { findings.warning("Gamma", "only a warning") }),
            started = listOf(countingStarted(started)),
        )

        testApplication {
            application { setupLifecycle(k) }
            startApplication()
        }

        started.get() shouldBe 1
        findings.warnings shouldBe listOf(AppStartFindings.Finding("Gamma", "only a warning"))
    }

    "a later hook sees the errors reported so far" {
        val findings = AppStartFindings()
        val seen = mutableListOf<Boolean>()

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.Early) { seen.add(findings.hasErrors()) },
                hook(ExecutionOrder.Normal) { findings.error("Alpha", "a problem") },
                hook(ExecutionOrder.Late) { seen.add(findings.hasErrors()) },
            ),
        )

        shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }

        seen shouldBe listOf(false, true)
    }

    "a hook that throws AppStartException stops the start at once, its message joining the errors reported before it" {
        val findings = AppStartFindings()
        val afterRan = AtomicInteger(0)
        val own = AppStartException("the hook's own reason")

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.Early) { findings.error("Alpha", "reported before") },
                ThrowingHook(own),
                hook(ExecutionOrder.Late) {
                    afterRan.incrementAndGet()
                    findings.error("Beta", "reported after")
                },
            ),
        )

        val thrown = shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }

        thrown.message shouldContain "2 error(s)"
        thrown.message shouldContain "[Alpha] reported before"
        thrown.message shouldContain "[ThrowingHook] the hook's own reason"
        thrown.message shouldNotContain "reported after"
        // The hook's exception is the cause; coroutine stack-trace recovery may put a copy of it in between
        generateSequence(thrown.cause) { it.cause }.any { it === own } shouldBe true
        afterRan.get() shouldBe 0
    }

    "the start checks run before every other execution order" {
        listOf(
            ExecutionOrder.ExtremelyEarly, ExecutionOrder.VeryEarly, ExecutionOrder.Early, ExecutionOrder.Normal,
            ExecutionOrder.Late, ExecutionOrder.VeryLate, ExecutionOrder.ExtremelyLate,
        ).forEach { (ExecutionOrder.StartChecks > it) shouldBe true }
    }
})

/** Throws [error] as its own [AppStartException]. */
private class ThrowingHook(private val error: AppStartException) : OnAppStarting {
    override suspend fun onAppStarting(application: Application) = throw error
}
