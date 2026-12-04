package io.peekandpoke.funktor

import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.SessionStore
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
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.hooks.Timestamped
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.future.await

//  ULTRA-00379: an app with several start-up problems at once fails with ONE AppStartException naming all of them  ////

data class Sf0Stamped(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

/** Stores a [Timestamped] entity but forgets the hook: the repository hook check reports it. */
class Sf0UnstampedRepo(driver: KarangoDriver) : EntityRepository<Sf0Stamped>(
    name = "start_findings_e2e_unstamped",
    storedType = kType(),
    driver = driver,
)

data class Sf0Thing(val name: String)

/** A healthy Monko repository: its collection shows whether the start ensured the repositories. */
class Sf0MonkoRepo(driver: MonkoDriver) : MonkoRepository<Sf0Thing>(
    name = "start_findings_e2e_monko",
    storedType = kType(),
    driver = driver,
)

/** A Monko repository on a server that does not exist while [unreachable] is set (nothing listens on port 1). */
class Sf0RemoteRepo(driver: MonkoDriver) : MonkoRepository<Sf0Thing>(
    name = "start_findings_e2e_remote",
    storedType = kType(),
    driver = driver,
) {
    companion object {
        @Volatile
        var unreachable = false

        private val nowhere: MongoClient by lazy {
            MongoClient.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=300&connectTimeoutMS=300")
        }

        /** [real] while reachable; else the same codec and scope on a client for a server that is not there. */
        fun driverFor(real: MonkoDriver): MonkoDriver = when (unreachable) {
            false -> real
            true -> MonkoDriver(
                lazyCodec = lazy { real.codec },
                lazyClient = lazy { nowhere },
                lazyDatabase = lazy { nowhere.getDatabase(real.database.name) },
                log = real.log,
                hookScope = real.hookScope,
            )
        }
    }
}

/** A second realm with the id of [TestUserRealm]. */
class Sf0TwinRealm(inner: TestUserRealm) : AuthRealm<TestUser> by inner

/** Funktor auth with no session store, a duplicate realm, a repository missing its hook, an unreachable repository. */
private val sf0BrokenApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktor(
                    config = config,
                    rest = { jwt() },
                    logging = { useKarango() },
                    cluster = { useKarango() },
                    messaging = { useKarango() },
                    saas = { useKarango() },
                    auth = {},
                )

                karango(config = ArangoDbConfig.forUnitTests)
                monko(config = MongoDbConfig.forUnitTests)

                dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

                module(TestUserModule)
                dynamic(Sf0TwinRealm::class)

                dynamic(Sf0UnstampedRepo::class)
                dynamic(Sf0MonkoRepo::class)
                dynamic(Sf0RemoteRepo::class) { driver: MonkoDriver -> Sf0RemoteRepo(Sf0RemoteRepo.driverFor(driver)) }
            }
        )
    },
)

/** The acceptance of ULTRA-00379. */
class StartFindingsE2eSpec : AppSpec<FunktorAllTestConfig>(sf0BrokenApp) {
    init {
        "an app with several problems fails with ONE AppStartException naming all, and ensures no repository" {
            // AppSpec ensured every repository before this test; drop two so the start alone decides
            val arangoCollection = kontainer.get(KarangoDriver::class).arangoDb.collection("start_findings_e2e_unstamped")
            if (arangoCollection.exists().await()) arangoCollection.drop().await()

            val monkoDatabase = kontainer.get(MonkoDriver::class).database
            monkoDatabase.getCollection<Sf0Thing>("start_findings_e2e_monko").drop()

            Sf0RemoteRepo.unreachable = true

            val thrown = try {
                shouldThrowAny {
                    testApp(host = "api.funktor.local").anonymous {
                        request(HttpMethod.Get, "/") {}
                    }
                }
            } finally {
                Sf0RemoteRepo.unreachable = false
            }

            val startErrors = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().toList()

            withClue("the start failed with an AppStartException, not with something else: $thrown") {
                startErrors.isNotEmpty() shouldBe true
            }

            // Coroutine stack-trace recovery may copy an exception, the original as its cause: one message, not one
            withClue("ONE AppStartException, not one wrapping another: $startErrors") {
                startErrors.map { it.message }.distinct().size shouldBe 1
            }

            startErrors.first().message.shouldNotBeNull().let { message ->
                withClue("the repository hook check:\n$message") {
                    message shouldContain "'start_findings_e2e_unstamped'"
                    message shouldContain "TimestampedHook"
                }
                withClue("the session store check:\n$message") {
                    message shouldContain SessionStore.Unconfigured.MESSAGE
                }
                withClue("the duplicate realm check:\n$message") {
                    message shouldContain "Found duplicated authentication realms"
                    message shouldContain TestUserRealm.REALM.value
                }
            }

            withClue("errors existed, so no repository was ensured: neither collection was created") {
                arangoCollection.exists().await() shouldBe false
                monkoDatabase.listCollectionNames().toList().contains("start_findings_e2e_monko") shouldBe false
            }
        }
    }
}
