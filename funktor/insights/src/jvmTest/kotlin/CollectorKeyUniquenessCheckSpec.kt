package io.peekandpoke.funktor.insights

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.server.application.ApplicationCall
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.insights.collectors.AppConfigCollector
import io.peekandpoke.funktor.insights.collectors.KontainerCollector
import io.peekandpoke.funktor.insights.collectors.LogCollector
import io.peekandpoke.funktor.insights.collectors.RequestCollector
import io.peekandpoke.funktor.insights.collectors.ResponseCollector
import io.peekandpoke.funktor.insights.collectors.RoutingCollector
import io.peekandpoke.funktor.insights.collectors.RuntimeCollector
import io.peekandpoke.funktor.insights.collectors.UserCollector
import io.peekandpoke.funktor.insights.collectors.VaultCollector
import io.peekandpoke.ultra.common.SimpleLookup
import org.slf4j.helpers.NOPLogger

/** The duplicate-key check reports an error to [AppStartFindings]; the lifecycle's gate then stops the start. */
class CollectorKeyUniquenessCheckSpec : StringSpec({

    // Three DISTINCT classes on purpose: `SimpleLookup` keys by runtime class, so two instances of one
    // class silently collapse into a single entry and no duplicate would ever be seen.
    class Alpha(override val key: String) : InsightsCollector {
        override fun finish(call: ApplicationCall) = Slice
    }

    class Beta(override val key: String) : InsightsCollector {
        override fun finish(call: ApplicationCall) = Slice
    }

    class Gamma(override val key: String) : InsightsCollector {
        override fun finish(call: ApplicationCall) = Slice
    }

    fun findingsOver(vararg collectors: InsightsCollector) = AppStartFindings().also {
        CollectorKeyUniquenessCheck(SimpleLookup { collectors.toList() }, it).check(NOPLogger.NOP_LOGGER)
    }

    "a duplicate key is an error naming both offenders" {
        val findings = findingsOver(Alpha("request"), Beta("response"), Gamma("request"))

        val error = findings.errors.single()
        error.source shouldBe CollectorKeyUniquenessCheck.SOURCE
        error.message shouldContain "'request'"
        // names both offenders, so the message points at the collision instead of merely reporting one
        error.message shouldContain "Alpha"
        error.message shouldContain "Gamma"
        // and does not drag in the innocent one
        error.message shouldNotContain "Beta"
    }

    "a check that cannot run is ONE error (fail closed)" {
        val findings = AppStartFindings()

        CollectorKeyUniquenessCheck(SimpleLookup<InsightsCollector> { error("x") }, findings).check(NOPLogger.NOP_LOGGER)

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                CollectorKeyUniquenessCheck.SOURCE,
                "The collector key check could not run (IllegalStateException), see the log",
            ),
        )
    }

    "distinct keys report nothing" {
        findingsOver(Alpha("request"), Beta("response"), Gamma("user")).errors.shouldBeEmpty()
    }

    "the built-in collectors declare nine distinct keys" {
        // Read off the collectors themselves, not a list written here — a new built-in that reuses an
        // existing key fails this rather than someone's boot.
        val keys = listOf(
            RequestCollector.KEY, ResponseCollector.KEY, UserCollector.KEY, RoutingCollector.KEY,
            AppConfigCollector.KEY, KontainerCollector.KEY, RuntimeCollector.KEY, LogCollector.KEY,
            VaultCollector.KEY,
        )

        keys.distinct() shouldBe keys
        keys.size shouldBe 9
    }
}) {
    private object Slice : InsightsCollectorData
}
