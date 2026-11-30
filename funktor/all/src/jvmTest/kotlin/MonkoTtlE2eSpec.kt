package io.peekandpoke.funktor

import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.auth.AuthRecordStorage
import io.peekandpoke.funktor.auth.db.monko.MonkoAuthRecordsRepo
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobArchived
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobRetryPolicy
import io.peekandpoke.funktor.cluster.backgroundjobs.monko.MonkoBackgroundJobsArchiveRepo
import io.peekandpoke.funktor.cluster.storage.RandomCacheStorage
import io.peekandpoke.funktor.cluster.storage.monko.MonkoRandomCacheRepository
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.inspect.cluster.storage.RawCacheDataModel
import io.peekandpoke.funktor.inspect.logging.api.LogEntryModel
import io.peekandpoke.funktor.logging.LogsStorage
import io.peekandpoke.funktor.logging.monko.MonkoLogAppender
import io.peekandpoke.funktor.logging.monko.MonkoLogRepository
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.LogEvent
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.flow.firstOrNull
import org.bson.Document
import org.bson.types.ObjectId
import java.time.ZonedDateTime
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

//  ULTRA-00371: the four Monko TTL indexes sit on a BSON Date copy of `expiresAt`  ///////////////////////////////////

private const val TTL_LOGS = "ttl_e2e_logs"
private const val TTL_AUTH = "ttl_e2e_auth_records"
private const val TTL_CACHE = "ttl_e2e_random_cache"
private const val TTL_ARCHIVE = "ttl_e2e_jobs_archive"

/** Logging, cluster and auth on Monko, each TTL collection under a name of this spec alone. */
private fun createMonkoTtlBlueprint(config: FunktorAllTestConfig) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useMonko(repoName = TTL_LOGS) },
        cluster = { useMonko(backgroundJobsArchiveRepoName = TTL_ARCHIVE, storageRandomCacheRepoName = TTL_CACHE) },
        messaging = { useKarango() },
        saas = { useKarango() },
        auth = { useMonko(authRecordsRepoName = TTL_AUTH) },
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

    module(TestUserModule)
}

private val monkoTtlTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createMonkoTtlBlueprint(config)) },
)

/**
 * End-to-end on the app's four Monko TTL collections: every write path writes `_ttl`, a BSON Date of `expiresAt`
 * (epoch seconds), the TTL index `ttl-expiresAt` covers `_ttl`, and an old index of that name on `expiresAt` is
 * rebuilt on `_ttl` by ensure, not left behind. The server deleting by it is tested once, in monko (MonkoTtlSpec).
 */
class MonkoTtlE2eSpec : AppSpec<FunktorAllTestConfig>(monkoTtlTestApp) {

    private val driver by service(MonkoDriver::class)

    private val logRepo by service(MonkoLogRepository::class)
    private val logAppender by service(MonkoLogAppender::class)
    private val logs by service(LogsStorage::class)

    private val authRepo by service(MonkoAuthRecordsRepo::class)
    private val authRecords by service(AuthRecordStorage::class)

    private val cacheRepo by service(RandomCacheStorage.Adapter.Vault.Repo::class)
    private val cache by service(RandomCacheStorage::class)

    private val archiveRepo by service(MonkoBackgroundJobsArchiveRepo::class)
    private val archive by service(BackgroundJobs.Archive::class)

    /** Seeded per JVM, so a document from an earlier run can never make a check pass. */
    private val run = UUID.randomUUID().toString()

    private val thirtyDays = 30L * 24 * 60 * 60

    /** The stored document of [key] as MongoDB holds it. */
    private suspend fun raw(collection: String, key: String): Document {
        val id: Any = if (ObjectId.isValid(key)) ObjectId(key) else key
        return driver.database.getCollection<Document>(collection).find(Filters.eq("_id", id)).firstOrNull()
            .shouldNotBeNull()
    }

    /** [doc] carries `_ttl`, the BSON Date of its `expiresAt` epoch seconds. */
    private fun shouldHaveTtlDate(doc: Document, expiresAt: Long) {
        (doc["expiresAt"] as Number).toLong() shouldBe expiresAt
        doc["_ttl"].shouldBeInstanceOf<Date>().time shouldBe expiresAt * 1000
    }

    /** The TTL index `ttl-expiresAt` covers `_ttl` with [expireAfter]; no index is left on `expiresAt`. */
    private suspend fun shouldHaveTtlIndexOnDate(repo: MonkoRepository<*>, expireAfter: Long) {
        val indexes = driver.listIndexes(repo.name)

        val ttl = indexes.single { it["name"] == "ttl-expiresAt" }
        (ttl["key"] as Document).keys.toList() shouldContainExactly listOf("_ttl")
        (ttl["expireAfterSeconds"] as Number).toLong() shouldBe expireAfter

        indexes.filter { (it["key"] as Document).containsKey("expiresAt") }.shouldBeEmpty()

        repo.validateIndexes().let {
            it.missingIndexes.shouldBeEmpty()
            it.excessIndexes.shouldBeEmpty()
        }
    }

    /** Replaces the TTL index by the shape deployed before the fix: `ttl-expiresAt` on `expiresAt`. */
    private suspend fun deployOldTtlIndex(collection: String) {
        driver.listIndexes(collection).filter { it["name"] == "ttl-expiresAt" }.forEach {
            driver.dropIndex(collection, indexName = "ttl-expiresAt")
        }
        driver.createIndex(
            collection,
            Document("expiresAt", 1),
            IndexOptions().name("ttl-expiresAt").expireAfter(0L, TimeUnit.SECONDS),
        )
    }

    /** Any request starts the app; its start ensures the indexes. */
    private suspend fun startApp() = apiApp {
        anonymous { request(HttpMethod.Get, "/_/ttl-e2e/start") {} }
    }

    private fun epochSecondsIn(seconds: Long) = System.currentTimeMillis() / 1000 + seconds

    init {
        // Fresh collections: the app's start creates them with the indexes as defined
        beforeSpec {
            listOf(TTL_LOGS, TTL_AUTH, TTL_CACHE, TTL_ARCHIVE).forEach {
                driver.database.getCollection<Document>(it).drop()
            }
        }

        "The app starts: the TTL index of each of the four collections covers _ttl" {
            // The first request starts the app, whose start ensures the indexes.
            startApp()

            shouldHaveTtlIndexOnDate(logRepo, expireAfter = thirtyDays)
            shouldHaveTtlIndexOnDate(authRepo, expireAfter = 0)
            shouldHaveTtlIndexOnDate(cacheRepo as MonkoRandomCacheRepository, expireAfter = 0)
            shouldHaveTtlIndexOnDate(archiveRepo, expireAfter = 0)
        }

        "An old TTL index on expiresAt is rebuilt on _ttl by ensure, none is left behind" {
            startApp()

            listOf(logRepo, authRepo, cacheRepo as MonkoRandomCacheRepository, archiveRepo).forEach { repo ->
                withClue(repo.name) {
                    deployOldTtlIndex(repo.name)

                    repo.ensureIndexes()

                    shouldHaveTtlIndexOnDate(repo, expireAfter = if (repo === logRepo) thirtyDays else 0)
                }
            }
        }

        "Logs: the appender (insert) and an update (save) write _ttl" {
            startApp()
            val message = "ttl-e2e-$run"

            logAppender.append(
                LogEvent(ts = ZonedDateTime.now(), level = LogLevel.WARNING, message = message, loggerName = "ttl")
            )

            val stored = logRepo.findAll().toList().single { it.value.message == message }
            val inserted = raw(TTL_LOGS, stored._key)
            shouldHaveTtlDate(inserted, stored.value.expiresAt)

            logs.update(logs.getById(stored._key).shouldNotBeNull().copy(state = LogEntryModel.State.Ack))

            raw(TTL_LOGS, stored._key).let {
                it["state"] shouldBe "Ack"
                shouldHaveTtlDate(it, stored.value.expiresAt)
            }
        }

        "Auth records: create (insert), save and the claimed replace write _ttl, and follow expiresAt" {
            startApp()
            val realm = RealmId("ttl-e2e")
            val inAnHour = epochSecondsIn(3600)

            val created = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = realm,
                    ownerId = UserId("ttl-e2e-$run"),
                    expiresAt = inAnHour,
                    tokenHash = TokenHash.of("ttl-e2e-$run"),
                )
            )
            shouldHaveTtlDate(raw(TTL_AUTH, created._key), inAnHour)

            // Read back: the extra field does not disturb waking the record
            authRepo.findById(created._key).shouldNotBeNull().value
                .shouldBeInstanceOf<AuthRecord.PasswordRecoveryToken>().let {
                    it.expiresAt shouldBe inAnHour
                    it.tokenHash shouldBe created.value.tokenHash
                }

            val saved = authRepo.save(created.modify { it.copy(expiresAt = inAnHour + 10) })
            shouldHaveTtlDate(raw(TTL_AUTH, saved._key), inAnHour + 10)

            val replaced = authRecords.replaceIfUnclaimed(saved.modify { it.copy(expiresAt = inAnHour + 20) })
            replaced.shouldNotBeNull()
            shouldHaveTtlDate(raw(TTL_AUTH, saved._key), inAnHour + 20)
        }

        "Random cache: the first put (insert) and the next one (save) write _ttl" {
            startApp()
            val category = RandomCacheStorage.category<String>(
                id = "ttl-e2e",
                policy = RawCacheDataModel.Policy.ServeCacheAndRefresh(ttl = 3600),
            )
            val bound = category.bind("ttl-e2e-$run")

            cache.put(bound, "first")
            val stored = cacheRepo.findAll().toList().single { it.value.dataId == bound.dataId }
            shouldHaveTtlDate(raw(TTL_CACHE, stored._key), stored.value.expiresAt)

            cache.put(bound, "second")
            val again = cacheRepo.findById(stored._key).shouldNotBeNull()
            again.value.data shouldBe "second"
            shouldHaveTtlDate(raw(TTL_CACHE, stored._key), again.value.expiresAt)
        }

        "Background jobs archive: archiving (insert) writes _ttl" {
            startApp()
            val expiresAt = epochSecondsIn(3600)
            val type = "ttl-e2e-$run"

            archive.save(
                BackgroundJobArchived(
                    type = type,
                    data = null,
                    dataHash = 0,
                    retryPolicy = BackgroundJobRetryPolicy.None,
                    results = emptyList(),
                    createdAt = null,
                    archivedAt = MpInstant.now(),
                    expiresAt = expiresAt,
                )
            )

            val stored = archiveRepo.findAll().toList().single { it.value.type == type }
            shouldHaveTtlDate(raw(TTL_ARCHIVE, stored._key), expiresAt)
        }
    }
}
