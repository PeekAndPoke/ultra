package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.hooks.Timestamped
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import kotlinx.coroutines.future.await

//  ULTRA-00103: an entity with a hook marker whose repository does not mount the hook stops the app at start  //////

data class Hc0Stamped(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

/** Stores a [Timestamped] entity but forgets [TimestampedHook]. */
class Hc0UnstampedRepo(driver: KarangoDriver) : EntityRepository<Hc0Stamped>(
    name = "hook_check_e2e_unstamped",
    storedType = kType(),
    driver = driver,
)

/** The same entity with the hook mounted. */
class Hc0StampedRepo(driver: KarangoDriver, timestamped: TimestampedHook) : EntityRepository<Hc0Stamped>(
    name = "hook_check_e2e_stamped",
    storedType = kType(),
    driver = driver,
    hooks = Repository.Hooks.of(timestamped.onBeforeSave()),
)

private val hc0MisconfiguredApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend { dynamic(Hc0UnstampedRepo::class) }) },
)

private val hc0ConfiguredApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend { dynamic(Hc0StampedRepo::class) }) },
)

/** Every funktor module on Monko, so the check also covers the Monko repositories (the suite's app is on Karango). */
private val hc0MonkoApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktor(
                    config = config,
                    rest = { jwt() },
                    logging = { useMonko(repoName = "hook_check_e2e_logs") },
                    cluster = { useMonko() },
                    messaging = { useMonko() },
                    saas = { useMonko() },
                    auth = { useMonko() },
                )

                karango(config = ArangoDbConfig.forUnitTests)
                monko(config = MongoDbConfig.forUnitTests)

                dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

                module(TestUserModule)
            }
        )
    },
)

/** Starts the app with a first request, then runs the check again: no errors, no warnings, nothing skipped. */
private suspend fun AppSpec<FunktorAllTestConfig>.startsCleanly() {
    testApp(host = "api.funktor.local").anonymous {
        request(HttpMethod.Get, "/") {}
    }

    val report = kontainer.get(Database::class).validateHooks()

    withClue("errors: ${report.errors}") { report.errors.isEmpty() shouldBe true }
    withClue("warnings: ${report.warnings}") { report.warnings.isEmpty() shouldBe true }
    withClue("skipped: ${report.skipped}") { report.skipped.isEmpty() shouldBe true }
}

/** A misconfigured app does not start: the first request starts it, and the start fails. */
class RepositoryHookCheckE2eSpec : AppSpec<FunktorAllTestConfig>(hc0MisconfiguredApp) {
    init {
        "an app whose repository lacks the hook for its entity's marker does not start, and says why" {
            // AppSpec ensured every repository before this test; drop the bad one so the start alone decides
            val collection = kontainer.get(KarangoDriver::class).arangoDb.collection("hook_check_e2e_unstamped")
            if (collection.exists().await()) collection.drop().await()

            val thrown = shouldThrowAny {
                testApp(host = "api.funktor.local").anonymous {
                    request(HttpMethod.Get, "/") {}
                }
            }

            val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

            withClue("the start failed with an AppStartException, not with something else: $thrown") {
                startError.shouldNotBeNull()
            }

            startError!!.message.shouldNotBeNull().let { message ->
                message shouldContain "Repository hook check failed"
                message shouldContain "'hook_check_e2e_unstamped'"
                message shouldContain Hc0Stamped::class.qualifiedName!!
                message shouldContain "TimestampedHook"
            }

            withClue("the check runs before the repositories are ensured: the bad repository's collection was not created") {
                collection.exists().await() shouldBe false
            }
        }
    }
}

/** The same app with the hook mounted starts, and the check finds nothing in any of its repositories. */
class RepositoryHookCheckCleanE2eSpec : AppSpec<FunktorAllTestConfig>(hc0ConfiguredApp) {
    init {
        "the same app with the hook mounted starts, and the check finds nothing" {
            startsCleanly()

            kontainer.get(Database::class).getRepository("hook_check_e2e_stamped").name shouldBe "hook_check_e2e_stamped"
        }
    }
}

/** Every funktor module on Monko starts, and the check finds nothing in any of their repositories. */
class RepositoryHookCheckMonkoE2eSpec : AppSpec<FunktorAllTestConfig>(hc0MonkoApp) {
    init {
        "an app with every funktor module on Monko starts, and the check finds nothing" {
            startsCleanly()
        }
    }
}
