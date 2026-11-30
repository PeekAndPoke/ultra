package io.peekandpoke.funktor

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.db.karango.KarangoAuthRecordsRepo
import io.peekandpoke.funktor.auth.db.monko.MonkoAuthRecordsRepo
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.insights.api.InsightsApi
import io.peekandpoke.funktor.insights.api.InsightsApiFeature
import io.peekandpoke.funktor.insights.api.InsightsRecordSummary
import io.peekandpoke.funktor.logging.karango.KarangoLogEntry
import io.peekandpoke.funktor.logging.karango.KarangoLogRepository
import io.peekandpoke.funktor.logging.monko.MonkoLogAppender
import io.peekandpoke.funktor.logging.monko.MonkoLogRepository
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.matrixTest2d
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.lang.property
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.LogAppender
import io.peekandpoke.ultra.log.LogEvent
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.model.Paged
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import org.bson.Document
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

//  ULTRA-00300: a driver or codec error that escapes a handler carries no stored or queried value  ///////////////////

/** What the drivers store: one string, the secret of each case. */
data class Dl0Thing(val email: String)

class Dl0KaThingsRepo(driver: KarangoDriver) : EntityRepository<Dl0Thing>(
    name = "driver_errors_ka_things",
    storedType = kType(),
    driver = driver,
)

/** A unique index over a VALUE, as an app's unique email index is. */
class Dl0MoThingsRepo(driver: MonkoDriver) : MonkoRepository<Dl0Thing>(
    name = "driver_errors_mo_things",
    storedType = kType(),
    driver = driver,
) {
    override fun MonkoIndexBuilder<Dl0Thing>.buildIndexes() {
        uniqueIndex { field { it.property<String>("email") } }
    }
}

/** Every line the app logs, formatted as a console or a file appender writes it. */
class Dl0CapturingAppender : LogAppender {
    val lines = CopyOnWriteArrayList<String>()

    override suspend fun append(event: LogEvent) {
        lines.add(LogAppender.format(event))
    }
}

enum class Dl0Backend { KARANGO, MONKO }

enum class Dl0Failure(val segment: String) {
    /** Karango: a second insert under the same `_key` (1210). Monko: the same email under a unique index (E11000). */
    DUPLICATE_KEY("duplicate-key"),

    /** A stored auth record whose `_type` was removed: it cannot be awoken. */
    MISSING_TYPE("missing-type"),

    /** A stored auth record missing a required field: it cannot be awoken. */
    MISSING_FIELD("missing-field"),
}

data class Dl0Params(val backend: String, val failure: String)

/** Auth records on their own collections, so a corrupt one never meets another spec. */
private fun Kontainer.dl0KaAuth() = KarangoAuthRecordsRepo(
    name = "driver_errors_ka_auth_records",
    driver = get(KarangoDriver::class),
    onAfterSaves = emptyList(),
    timestamped = get(TimestampedHook::class),
)

private fun Kontainer.dl0MoAuth() = MonkoAuthRecordsRepo(
    name = "driver_errors_mo_auth_records",
    driver = get(MonkoDriver::class),
    onAfterSaves = emptyList(),
    timestamped = get(TimestampedHook::class),
)

class Dl0Api : ApiRoutes("driver-errors-e2e", authFloor = { isSuperUser() }) {

    companion object {
        /** Seeded per JVM, so a value from an earlier run can never make the leak check pass by accident. */
        val secret: String = "dl0-secret-${UUID.randomUUID()}"

        /** The key of the corrupt auth record on both backends. */
        const val CORRUPT_KEY = "dl0-corrupt"
    }

    /** Lets the failure of the case escape: the status pages log it and answer 500. */
    val provoke = route {
        get<Dl0Params, ApiResponse<String>>("/_/e2e/driver-errors/{backend}/{failure}").handle { params ->
            val kontainer = call.kontainer

            when (Dl0Backend.valueOf(params.backend) to Dl0Failure.entries.single { it.segment == params.failure }) {
                Dl0Backend.KARANGO to Dl0Failure.DUPLICATE_KEY -> kontainer.get(Dl0KaThingsRepo::class).apply {
                    insert(New(_key = secret, value = Dl0Thing(email = "first")))
                    insert(New(_key = secret, value = Dl0Thing(email = "second")))
                }

                Dl0Backend.MONKO to Dl0Failure.DUPLICATE_KEY -> kontainer.get(Dl0MoThingsRepo::class).apply {
                    ensureIndexes()
                    insert(Dl0Thing(email = secret))
                    insert(Dl0Thing(email = secret))
                }

                Dl0Backend.KARANGO to Dl0Failure.MISSING_TYPE,
                Dl0Backend.KARANGO to Dl0Failure.MISSING_FIELD -> kontainer.dl0KaAuth().findById(CORRUPT_KEY)

                else -> kontainer.dl0MoAuth().findById(CORRUPT_KEY)
            }

            ApiResponse.ok("the failure did not happen")
        }
    }
}

class Dl0Feature : ApiFeature {
    val api = Dl0Api()
    override val name = "driver-errors-e2e"
    override val description = "Lets a driver or codec error escape a handler (ULTRA-00300)"
    override fun getRouteGroups() = listOf(api)
}

/** One depot for this spec alone, so the records in it are exactly its own. */
private val dl0DepotDir: String by lazy {
    createTempDirectory("funktor-all-driver-errors").toFile()
        .also { dir -> Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() }) }
        .absolutePath
}

private fun createDl0Blueprint(config: FunktorAllTestConfig) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useKarango(repoName = "driver_errors_ka_logs") },
        cluster = { useKarango() },
        messaging = { useKarango() },
        saas = { useKarango() },
        auth = { useKarango() },
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    dynamic(InsightsRepository::class) { InsightsFileRepository(dl0DepotDir) }

    module(TestUserModule)

    singleton(Dl0Feature::class)
    singleton(Dl0CapturingAppender::class)
    // The persisted log on Monko too, beside the Karango one `useKarango` wires: an appender and its store, no reader.
    singleton(MonkoLogAppender::class) { repo: Lazy<MonkoLogRepository> ->
        MonkoLogAppender(repo = repo, minLevel = LogLevel.INFO)
    }
    singleton(MonkoLogRepository::class) { driver: MonkoDriver ->
        MonkoLogRepository(driver = driver, repoName = "driver_errors_mo_logs")
    }
    dynamic(Dl0KaThingsRepo::class)
    dynamic(Dl0MoThingsRepo::class)
}

private val dl0TestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createDl0Blueprint(config)) },
)

/**
 * A driver or codec error that escapes a handler leaves no trace of the stored or queried value (ULTRA-00300) in:
 * the app log, the persisted log (both stores, Karango and Monko), the insights record (its log slice) and the
 * error answer, which outside production carries the stack trace. On both backends: a duplicate key, and a stored
 * record that cannot be awoken. A persisted entry counts only when it was written by the case's own request.
 */
class DriverErrorsLeakE2eSpec : AppSpec<FunktorAllTestConfig>(dl0TestApp) {

    private val insightsApi by service(InsightsApiFeature::class)
    private val capture by service(Dl0CapturingAppender::class)
    private val kaThings by service(Dl0KaThingsRepo::class)
    private val moThings by service(Dl0MoThingsRepo::class)
    private val kaDriver by service(KarangoDriver::class)
    private val moDriver by service(MonkoDriver::class)
    private val kaLogs by service(KarangoLogRepository::class)
    private val moLogs by service(MonkoLogRepository::class)
    private val jwt by service(JwtGenerator::class)
    private val rootKontainer by kontainer()

    private val secret get() = Dl0Api.secret

    private val superUser: String by lazy {
        jwt.createJwt(
            user = JwtUserData(
                id = UserId("dl0-e2e"),
                desc = "dl0 e2e",
                type = TestUser.USER_TYPE,
                email = EmailAddress("dl0-e2e@test.com"),
            ),
            permissions = UserPermissions(isSuperUser = true),
        )
    }

    /** The record a well-formed auth record would be, as the backend stores it, with [corruption] applied. */
    private fun corruptRecord(slumbered: Any?, corruption: Dl0Failure): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        val stored = (slumbered as Map<String, Any?>).toMutableMap()

        withClue("the codec writes the discriminator and the owner, or the corruption corrupts nothing") {
            stored.keys.contains("_type") shouldBe true
            stored.keys.contains("ownerId") shouldBe true
        }

        when (corruption) {
            Dl0Failure.MISSING_TYPE -> stored.remove("_type")
            Dl0Failure.MISSING_FIELD -> stored.remove("ownerId")
            Dl0Failure.DUPLICATE_KEY -> error("not a corruption")
        }

        return stored
    }

    private val record = AuthRecord.Password(
        realm = RealmId("dl0"),
        ownerId = UserId("dl0-owner"),
        token = Dl0Api.secret,
    )

    /** Puts the case's precondition in place: no earlier duplicate, or the corrupt record. */
    private suspend fun prepare(backend: Dl0Backend, failure: Dl0Failure) {
        when (backend to failure) {
            Dl0Backend.KARANGO to Dl0Failure.DUPLICATE_KEY -> kaThings.remove(secret)

            Dl0Backend.MONKO to Dl0Failure.DUPLICATE_KEY -> moThings.removeAll()

            Dl0Backend.KARANGO to Dl0Failure.MISSING_TYPE,
            Dl0Backend.KARANGO to Dl0Failure.MISSING_FIELD -> {
                val repo = rootKontainer.dl0KaAuth().apply { ensureRepository() }
                // Raw, as is the insert: a remove through the repository would read the corrupt record of a former run
                val collection = kaDriver.arangoDb.collection(repo.name)
                if (collection.documentExists(Dl0Api.CORRUPT_KEY).await()) {
                    collection.deleteDocument(Dl0Api.CORRUPT_KEY).await()
                }

                val raw = corruptRecord(kaDriver.codec.slumber(kType<AuthRecord>().type, record), failure)
                collection.insertDocument(raw + ("_key" to Dl0Api.CORRUPT_KEY)).await()
            }

            else -> {
                val repo = rootKontainer.dl0MoAuth()
                moDriver.deleteOne(repo.name, Dl0Api.CORRUPT_KEY)

                val raw = corruptRecord(moDriver.codec.slumber(kType<AuthRecord>().type, record), failure)
                moDriver.insertOne(repo.name, Document(raw + ("_id" to Dl0Api.CORRUPT_KEY)))
            }
        }
    }

    private suspend fun listRecords(): List<InsightsRecordSummary> {
        var items: List<InsightsRecordSummary> = emptyList()

        insightsApp {
            authenticate(superUser) {
                request(insightsApi.insights.listRecords, InsightsApiFeature.PagingParam(page = 1, epp = InsightsApi.MAX_EPP)) {
                    status shouldBe HttpStatusCode.OK
                    items = apiResponseData<Paged<InsightsRecordSummary>>()?.items ?: emptyList()
                }
            }
        }

        return items
    }

    /** The insights record of the request that came after [before] records, as the API serves it. */
    private suspend fun newRecord(before: Int): String {
        var found: List<InsightsRecordSummary> = emptyList()

        withTimeoutOrNull(10.seconds) {
            while (found.size <= before) {
                found = listRecords()
                if (found.size <= before) delay(25.milliseconds)
            }
        }

        withClue("no NEW insights record appeared within 10s (had $before)") {
            (found.size > before) shouldBe true
        }

        val ref = found.first().ref
        var body = ""

        insightsApp {
            authenticate(superUser) {
                request(insightsApi.insights.getRecord, InsightsApiFeature.RecordParam(ref.bucket, ref.file)) {
                    status shouldBe HttpStatusCode.OK
                    body = bodyAsText()
                }
            }
        }

        return body
    }

    /** The persisted log stores, each read whole: entry id to text. */
    private val logStores: Map<String, suspend () -> Map<String, String>> = mapOf(
        "karango" to { kaLogs.findAll().toList().associate { it._id to it.value.text() } },
        "monko" to { moLogs.findAll().toList().associate { it._id to it.value.text() } },
    )

    private fun KarangoLogEntry.text() = listOfNotNull(message, stackTrace).joinToString("\n")

    /** The ids of the entries about [path] in each store, before the request: an earlier run leaves its own. */
    private suspend fun persistedIds(path: String): Map<String, Set<String>> =
        logStores.mapValues { (_, read) -> read().filterValues { it.contains(path) }.keys }

    /**
     * Per store, the entries about [path] that are not in [before], once the asynchronous appender has written one.
     * An empty list for a store means the request's entry never arrived there.
     */
    private suspend fun newPersistedEntries(path: String, before: Map<String, Set<String>>): Map<String, List<String>> =
        logStores.mapValues { (store, read) ->
            var entries: List<String> = emptyList()

            withTimeoutOrNull(10.seconds) {
                while (entries.isEmpty()) {
                    entries = read()
                        .filter { (id, text) -> id !in before.getValue(store) && text.contains(path) }
                        .values.toList()
                    if (entries.isEmpty()) delay(25.milliseconds)
                }
            }

            entries
        }

    init {
        "an error escaping a handler carries no stored or queried value (ULTRA-00300)" - {
            matrixTest2d<Dl0Backend, Dl0Failure> {
                dim1(Dl0Backend.entries)
                dim2(Dl0Failure.entries)

                default("in the app log, the persisted log, the insights record, the answer") { backend, failure ->
                    "$backend / $failure" {
                        prepare(backend, failure)

                        val path = "/_/e2e/driver-errors/$backend/${failure.segment}"
                        val before = listRecords().size
                        val persistedBefore = persistedIds(path)
                        capture.lines.clear()

                        var answer = ""

                        insightsApp {
                            authenticate(superUser) {
                                request(HttpMethod.Get, path) {
                                    status shouldBe HttpStatusCode.InternalServerError
                                    answer = bodyAsText()
                                }
                            }
                        }

                        val expected = when (failure) {
                            Dl0Failure.DUPLICATE_KEY -> when (backend) {
                                Dl0Backend.KARANGO -> "KarangoQueryException"
                                Dl0Backend.MONKO -> "MonkoQueryException"
                            }

                            else -> "AwakerException"
                        }

                        val logged = capture.lines.toList()
                        val record = newRecord(before)
                        val persisted = newPersistedEntries(path, persistedBefore)

                        assertSoftly {
                            withClue("the error answer, outside production with the stack trace") {
                                answer shouldNotContain secret
                            }
                            withClue("the app log") {
                                logged.joinToString("\n") shouldNotContain secret
                            }
                            withClue("the insights record, its log slice included") {
                                record shouldNotContain secret
                            }
                            persisted.forEach { (store, entries) ->
                                withClue("the persisted log, $store store") {
                                    entries.joinToString("\n") shouldNotContain secret
                                }
                            }
                        }

                        withClue("the error reached every one of them, or the checks above prove nothing") {
                            answer shouldContain expected
                            logged.filter { it.contains("Internal Error") && it.contains(path) }
                                .joinToString("\n") shouldContain expected
                            record shouldContain expected
                            persisted.forEach { (store, entries) ->
                                withClue("the persisted log, $store store: an entry of THIS request") {
                                    entries.shouldNotBeEmpty()
                                    entries.joinToString("\n") shouldContain expected
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
