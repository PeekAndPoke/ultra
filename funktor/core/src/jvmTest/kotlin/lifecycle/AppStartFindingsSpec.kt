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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.slf4j.Logger
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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

    "every error of every check is listed in ONE AppStartException, after the last check, before anything else runs" {
        val findings = AppStartFindings()
        val lastCheckRan = AtomicInteger(0)
        val writerRan = AtomicInteger(0)
        val started = AtomicInteger(0)
        val moduleCodeRan = AtomicInteger(0)

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.StartChecks + 2) { findings.error("Alpha", "the first problem") },
                hook(ExecutionOrder.StartChecks + 1) {
                    findings.error("Beta", "the second problem\nwith a second line")
                },
                hook(ExecutionOrder.StartChecks) {
                    lastCheckRan.incrementAndGet()
                    findings.warning("Gamma", "only a warning")
                },
                // Hooks with side effects after the checks: repairs, migrations, an ensured organisation. The first
                // two sit right below the band
                hook(ExecutionOrder.StartChecks - 1) { writerRan.incrementAndGet() },
                hook(ExecutionOrder.ExtremelyEarly) { writerRan.incrementAndGet() },
                hook(ExecutionOrder.Normal) { writerRan.incrementAndGet() },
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

        withClue("every check ran, after an error too") { lastCheckRan.get() shouldBe 1 }
        withClue("no hook after the checks ran") { writerRan.get() shouldBe 0 }
        withClue("the module code after the lifecycle did not run") { moduleCodeRan.get() shouldBe 0 }
        withClue("no OnAppStarted hook ran") { started.get() shouldBe 0 }
    }

    "an error reported after the checks skips every hook after it" {
        val findings = AppStartFindings()
        val ran = mutableListOf<String>()

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.StartChecks) { ran.add("check") },
                hook(ExecutionOrder.ExtremelyEarly) {
                    ran.add("ensure")
                    findings.error("Repositories", "Repository 'x' could not be set up")
                },
                hook(ExecutionOrder.VeryEarly) { ran.add("repairs") },
                hook(ExecutionOrder.Normal) { ran.add("organisation") },
            ),
        )

        shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }.message shouldContain "[Repositories] Repository 'x' could not be set up"

        ran shouldBe listOf("check", "ensure")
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

    "a later check sees the errors reported so far" {
        val findings = AppStartFindings()
        val seen = mutableListOf<Boolean>()

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.StartChecks + 2) { seen.add(findings.hasErrors()) },
                hook(ExecutionOrder.StartChecks + 1) { findings.error("Alpha", "a problem") },
                hook(ExecutionOrder.StartChecks) { seen.add(findings.hasErrors()) },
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

    "a check that throws AppStartException is a finding, the other checks still run, the first is the cause" {
        val findings = AppStartFindings()
        val writerRan = AtomicInteger(0)
        val own = AppStartException("the hook's own reason")

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.StartChecks + 2) { findings.error("Alpha", "reported before") },
                ThrowingHook(own),
                hook(ExecutionOrder.StartChecks) { findings.error("Beta", "reported after") },
                hook(ExecutionOrder.StartChecks - 1) { writerRan.incrementAndGet() },
            ),
        )

        val thrown = shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }

        thrown.message shouldBe "The app cannot start, 3 error(s) found at start:\n" +
                "  - [Alpha] reported before\n" +
                "  - [ThrowingHook] the hook's own reason\n" +
                "  - [Beta] reported after"
        // The hook's exception is the cause; coroutine stack-trace recovery may put a copy of it in between
        generateSequence(thrown.cause) { it.cause }.any { it === own } shouldBe true
        writerRan.get() shouldBe 0
    }

    "a check that throws anything else is a finding too, a timeout inside it as well" {
        val findings = AppStartFindings()
        val laterCheckRan = AtomicInteger(0)

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                IllegalStateCheck(),
                TimingOutCheck(),
                hook(ExecutionOrder.StartChecks) { laterCheckRan.incrementAndGet() },
            ),
        )

        shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }.message shouldBe "The app cannot start, 2 error(s) found at start:\n" +
                "  - [IllegalStateCheck] The hook could not run (IllegalStateException), see the log\n" +
                "  - [TimingOutCheck] The hook could not run (TimeoutCancellationException), see the log"

        laterCheckRan.get() shouldBe 1
    }

    "below the checks, a hook that throws AppStartException ends the run at once" {
        val findings = AppStartFindings()
        val laterRan = AtomicInteger(0)
        val own = AppStartException("the hook's own reason")

        val k = kontainerWith(
            findings = findings,
            starting = listOf(
                hook(ExecutionOrder.Early) { throw own },
                hook(ExecutionOrder.Normal) { laterRan.incrementAndGet() },
            ),
        )

        shouldThrow<AppStartException> {
            testApplication {
                application { setupLifecycle(k) }
                startApplication()
            }
        }.message shouldContain "the hook's own reason"

        laterRan.get() shouldBe 0
    }

    "the warnings are logged once, in one WARN line naming every warning" {
        val logged = mutableListOf<Pair<String, String>>()
        val log = Proxy.newProxyInstance(Logger::class.java.classLoader, arrayOf(Logger::class.java)) { _, method, args ->
            when {
                method.returnType == Boolean::class.javaPrimitiveType -> true
                method.returnType == String::class.java -> "capturing"
                else -> {
                    args?.firstOrNull()?.let { logged.add(method.name to it.toString()) }
                    null
                }
            }
        } as Logger

        AppStartFindings().apply {
            warning("Alpha", "the first warning")
            warning("Beta", "the second warning")
        }.gate(log)

        logged shouldBe listOf(
            "warn" to "App start: 2 warning(s):\n  - [Alpha] the first warning\n  - [Beta] the second warning"
        )
    }

    "the start checks run before every other execution order" {
        listOf(
            ExecutionOrder.ExtremelyEarly, ExecutionOrder.VeryEarly, ExecutionOrder.Early, ExecutionOrder.Normal,
            ExecutionOrder.Late, ExecutionOrder.VeryLate, ExecutionOrder.ExtremelyLate,
        ).forEach { (ExecutionOrder.StartChecks > it) shouldBe true }
    }
})

/** A check that throws [error] as its own [AppStartException]. */
private class ThrowingHook(private val error: AppStartException) : OnAppStarting {
    override val executionOrder get() = ExecutionOrder.StartChecks + 1

    override suspend fun onAppStarting(application: Application) = throw error
}

/** A check that fails with an [IllegalStateException]. */
private class IllegalStateCheck : OnAppStarting {
    override val executionOrder get() = ExecutionOrder.StartChecks + 1

    override suspend fun onAppStarting(application: Application) = error("broken")
}

/** A check whose own timeout fires, in a coroutine that is still active. */
private class TimingOutCheck : OnAppStarting {
    override val executionOrder get() = ExecutionOrder.StartChecks + 1

    override suspend fun onAppStarting(application: Application) {
        withTimeout(10.milliseconds) { delay(10.seconds) }
    }
}
