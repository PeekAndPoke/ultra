package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.peekandpoke.funktor.auth.AuthSystemAppHooks
import io.peekandpoke.funktor.cluster.vault.ValidateRepositoryHooksOnAppStarting
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.model.InsightsConfig
import io.peekandpoke.funktor.insights.CollectorKeyUniquenessCheck
import io.peekandpoke.funktor.insights.InsightsCollector
import io.peekandpoke.funktor.insights.InsightsCollectorData
import io.peekandpoke.funktor.insights.InsightsEnvironmentCheck
import io.peekandpoke.funktor.insights.collectors.RequestCollector
import io.peekandpoke.funktor.messaging.MessagingStartCheck
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.ValidateRoutesOnAppStarting
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import java.util.concurrent.atomic.AtomicInteger

//  ULTRA-00379: each start check reports into AppStartFindings; an error stops the start, a warning does not  ///////

/** Starts the app with a first request; it fails, and this returns the message of its [AppStartException]. */
private suspend fun AppSpec<FunktorAllTestConfig>.failedStartMessage(): String {
    val thrown = shouldThrowAny {
        testApp(host = "api.funktor.local").anonymous {
            request(HttpMethod.Get, "/") {}
        }
    }

    val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

    withClue("the start failed with an AppStartException, not with something else: $thrown") {
        startError.shouldNotBeNull()
    }

    return startError!!.message.shouldNotBeNull()
}

/** One error from [source], and nothing else. */
private fun String.shouldNameOneErrorFrom(source: String) {
    this shouldStartWith "The app cannot start, 1 error(s) found at start:\n  - [$source] "
}

//  Duplicate realm  ///////////////////////////////////////////////////////////////////////////////////////////////////

private val sf1TwinRealmApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend { dynamic(Sf0TwinRealm::class) }) },
)

/** Two realms with one id: the app does not start (an AuthError before ULTRA-00379, which the lifecycle only logged). */
class StartCheckDuplicateRealmE2eSpec : AppSpec<FunktorAllTestConfig>(sf1TwinRealmApp) {
    init {
        "an app with two realms of one id does not start, and names the id" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(AuthSystemAppHooks.SOURCE)
                it shouldContain "Found duplicated authentication realms"
                it shouldContain TestUserRealm.REALM.value
            }
        }
    }
}

//  Insights outside development  /////////////////////////////////////////////////////////////////////////////////////

private val sf2InsightsInProdApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(
                config.copy(
                    ktor = config.ktor.copy(deployment = KtorConfig.Deployment(environment = "prod")),
                    funktor = config.funktor.copy(insights = InsightsConfig(enabled = true)),
                )
            )
        )
    },
)

/** The insights switch on in production: the app does not start. */
class StartCheckInsightsEnvironmentE2eSpec : AppSpec<FunktorAllTestConfig>(sf2InsightsInProdApp) {
    init {
        "an app with insights on in production does not start, and names the environment" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(InsightsEnvironmentCheck.SOURCE)
                it shouldContain "'prod'"
            }
        }
    }
}

//  Production without a mail sender  /////////////////////////////////////////////////////////////////////////////////

private val sf7NoMailSenderApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(
                config.copy(
                    ktor = config.ktor.copy(deployment = KtorConfig.Deployment(environment = "prod")),
                    // insights is on in the test config and refused in production: off, so Messaging is the one error
                    funktor = config.funktor.copy(insights = InsightsConfig(enabled = false)),
                ),
                withMailSender = false,
            )
        )
    },
)

/** Production without `useSender`: the app does not start (ULTRA-00124), and the message names the opt-out. */
class StartCheckMessagingNoSenderE2eSpec : AppSpec<FunktorAllTestConfig>(sf7NoMailSenderApp) {
    init {
        "an app in production without a mail sender does not start, and names the fix" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(MessagingStartCheck.SOURCE)
                it shouldContain MessagingStartCheck.NO_SENDER
            }
        }
    }
}

//  Duplicate collector key  //////////////////////////////////////////////////////////////////////////////////////////

/** Claims the key of [RequestCollector]. */
class Sf3DuplicateKeyCollector : InsightsCollector {
    override val key = RequestCollector.KEY
    override fun finish(call: ApplicationCall): InsightsCollectorData = Sf3Slice
}

object Sf3Slice : InsightsCollectorData

private val sf3DuplicateKeyApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend { dynamic(Sf3DuplicateKeyCollector::class) }) },
)

/** Two insights collectors with one key: the app does not start. */
class StartCheckCollectorKeyE2eSpec : AppSpec<FunktorAllTestConfig>(sf3DuplicateKeyApp) {
    init {
        "an app with two insights collectors of one key does not start, and names both" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(CollectorKeyUniquenessCheck.SOURCE)
                it shouldContain "'${RequestCollector.KEY}'"
                it shouldContain "Sf3DuplicateKeyCollector"
                it shouldContain "RequestCollector"
            }
        }
    }
}

//  Route validation  /////////////////////////////////////////////////////////////////////////////////////////////////

/** Resolves an org-owned entity, but forgets OrgAwareParam: the org isolation boot check refuses it. */
data class Sf4UnboundParams(val org: Stored<Organisation>, val w: Stored<KaWidget>)

class Sf4Api : ApiRoutes("start-checks-e2e", authFloor = { authenticated() }) {
    val unbound = route {
        get<Sf4UnboundParams, ApiResponse<String>>("/e2e/start-checks/{org}/{w}").handle { ApiResponse.ok("x") }
    }
}

class Sf4Feature : ApiFeature {
    override val name = "start-checks-e2e"
    override val description = "ULTRA-00379: a route the boot checks refuse"
    override fun getRouteGroups() = listOf(Sf4Api())
}

private val sf4UnboundRouteApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                singleton(Sf4Feature::class)
                dynamic(KaWidgetsRepo::class)
            }
        )
    },
)

/** A route that resolves an org-owned entity without OrgAwareParam: the app does not start. */
class StartCheckRouteValidationE2eSpec : AppSpec<FunktorAllTestConfig>(sf4UnboundRouteApp) {
    init {
        "an app with a route the boot checks refuse does not start, and says how to fix it" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(ValidateRoutesOnAppStarting.SOURCE)
                it shouldContain "OrgAwareParam"
            }
        }
    }
}

//  A warning only  ///////////////////////////////////////////////////////////////////////////////////////////////////

data class Sf5Plain(val name: String = "")

/**
 * Mounts [TimestampedHook] on an entity without the marker: a warning of the repository hook check. The cast only
 * gets the misconfiguration past the compiler; nothing is ever saved here.
 */
@Suppress("UNCHECKED_CAST")
class Sf5OverHookedRepo(driver: KarangoDriver, timestamped: TimestampedHook) : EntityRepository<Sf5Plain>(
    name = "start_checks_e2e_over_hooked",
    storedType = kType(),
    driver = driver,
    hooks = Repository.Hooks.of(timestamped.onBeforeSave()) as Repository.Hooks<Sf5Plain>,
)

private val sf5WarningApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend { dynamic(Sf5OverHookedRepo::class) }) },
)

/** A warning does not stop the start; it is reported, not thrown. */
class StartCheckWarningOnlyE2eSpec : AppSpec<FunktorAllTestConfig>(sf5WarningApp) {
    init {
        "an app whose only finding is a warning starts, and the warning was reported" {
            testApp(host = "api.funktor.local").anonymous {
                request(HttpMethod.Get, "/") {}
            }

            val findings = kontainer.get(AppStartFindings::class)

            findings.errors.shouldBeEmpty()

            withClue("warnings: ${findings.warnings}") {
                findings.warnings.any {
                    it.source == ValidateRepositoryHooksOnAppStarting.SOURCE &&
                            it.message.contains("'start_checks_e2e_over_hooked'")
                } shouldBe true
            }
        }
    }
}

//  No writer runs after a failed check  //////////////////////////////////////////////////////////////////////////////

/** Stands in for a hook with side effects after the checks (a repair, a migration, an ensured organisation). */
class Sf6WriterProbe : AppLifeCycleHooks.OnAppStarting {
    companion object {
        val runs = AtomicInteger(0)
    }

    override suspend fun onAppStarting(application: Application) {
        runs.incrementAndGet()
    }
}

private val sf6MissingHookApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                dynamic(Sf0UnstampedRepo::class)
                singleton(Sf6WriterProbe::class)
            }
        )
    },
)

/** A check found an error: no hook after the checks runs, so nothing writes on a start that stops. */
class StartCheckSkipsWritersE2eSpec : AppSpec<FunktorAllTestConfig>(sf6MissingHookApp) {
    init {
        "an app whose repository misses its hook runs no hook after the checks" {
            Sf6WriterProbe.runs.set(0)

            failedStartMessage().shouldNameOneErrorFrom(ValidateRepositoryHooksOnAppStarting.SOURCE)

            withClue("the hook at Normal did not run") { Sf6WriterProbe.runs.get() shouldBe 0 }
        }
    }
}
