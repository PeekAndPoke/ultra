package io.peekandpoke.monko

import com.mongodb.MongoClientSettings
import com.mongodb.MongoCommandException
import com.mongodb.MongoException
import com.mongodb.MongoNodeIsRecoveringException
import com.mongodb.MongoNotPrimaryException
import com.mongodb.MongoServerException
import com.mongodb.client.model.IndexOptions
import io.peekandpoke.monko.lang.MongoIterableExpr
import io.peekandpoke.monko.lang.MongoPropertyPath
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.vault.VaultModels
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.bson.BsonDocument
import org.bson.Document
import org.bson.codecs.configuration.CodecRegistry
import org.bson.conversions.Bson
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * DSL builder for defining MongoDB indexes on a [MonkoRepository].
 *
 * Usage:
 * ```
 * override fun MonkoIndexBuilder<MyEntity>.buildIndexes() {
 *     persistentIndex {
 *         field { it.createdAt }
 *         field { it.status }
 *     }
 *
 *     ttlIndex {
 *         fromEpochSeconds { it.expiresAt }
 *     }
 *
 *     uniqueIndex {
 *         field { it.category }
 *         field { it.dataId }
 *     }
 * }
 * ```
 */
class MonkoIndexBuilder<T : Any>(private val repo: MonkoRepository<T>) {

    internal companion object {
        /** Encodes the partial filters for comparison; holds the codecs for the values inside them. */
        val codecRegistry: CodecRegistry = MongoClientSettings.getDefaultCodecRegistry()

        /** MongoDB: IndexNotFound. */
        const val INDEX_NOT_FOUND = 27

        /** The label a server puts on a write that failed for a passing reason and may be retried. */
        private const val RETRYABLE_WRITE_ERROR = "RetryableWriteError"

        /**
         * [e] when the server answered and refused this index: an index result that is logged, and the start goes on.
         * That is any [MongoServerException] (a conflict, duplicate values, a bad option, also 13 Unauthorized, so a
         * least-privilege app starts) except those below.
         *
         * Thrown, so the ensure of the repository fails and an app start stops: everything that is not a server's
         * answer (a timeout, a socket or an authentication failure, and client-side errors such as a
         * `CodecConfigurationException` for a definition the client cannot encode), and the server answers that are
         * about the server, not the index: [MongoNotPrimaryException], [MongoNodeIsRecoveringException] (including 91
         * ShutdownInProgress) and any error labelled `RetryableWriteError`.
         */
        fun refusalOrThrow(e: Exception): Exception = when {
            e !is MongoServerException -> throw e
            e is MongoNotPrimaryException || e is MongoNodeIsRecoveringException -> throw e
            e.hasErrorLabel(RETRYABLE_WRITE_ERROR) -> throw e
            else -> e
        }
    }

    /** Base builder for all index types. */
    abstract class BaseBuilder<T : Any>(protected val repo: MonkoRepository<T>) {

        private val fields = mutableListOf<String>()
        private var customName: String? = null

        /** The type prefix for auto-generated index names. */
        protected abstract val typePrefix: String

        /** Add a field to this index using a type-safe property path. */
        fun field(block: (MongoIterableExpr<T>) -> MongoPropertyPath<*, *>) {
            addField(block(repo.repoExpr).toFieldPath())
        }

        /** Adds the field [path] to the keys. */
        protected fun addField(path: String) {
            fields.add(path)
        }

        /** The fields the default name is made of. */
        protected open fun defaultNameFields(): List<String> = fields.toList()

        /** Set a custom name for this index. */
        fun name(name: String) {
            customName = name
        }

        /** Get the field paths for this index. */
        fun getFieldPaths(): List<String> = fields.toList()

        /** Get the effective index name (custom or auto-generated). */
        fun getEffectiveName(): String {
            val raw = customName ?: "$typePrefix${defaultNameFields().joinToString("-")}"
            return raw.replace(".", "_").trim()
        }

        /** Get details for validation reporting. */
        fun getIndexDetails(): VaultModels.IndexInfo = VaultModels.IndexInfo(
            name = getEffectiveName(),
            type = typePrefix.trimEnd('-'),
            fields = fields,
        )

        /** Build the MongoDB key document (all fields ascending). */
        protected fun buildKeys(): Document {
            val doc = Document()
            fields.forEach { doc[it] = 1 }
            return doc
        }

        /** Build the index options with the effective name. */
        protected open fun buildOptions(): IndexOptions {
            return IndexOptions().name(getEffectiveName())
        }

        /** Check if this definition matches an existing MongoDB index: same name and same shape. */
        fun matches(existing: Document): Boolean {
            val existingName = existing["name"]?.toString() ?: return false
            return existingName == getEffectiveName() && differencesTo(existing).isEmpty()
        }

        /**
         * How [existing] differs from this definition in keys (names, order and direction or kind), uniqueness,
         * sparse, partial-filter expression or TTL, empty when it does not. An absent flag is false, as MongoDB
         * does not store a false one.
         */
        fun differencesTo(existing: Document): List<String> {
            val desired = buildOptions()

            val existingFilter = existing["partialFilterExpression"] as? Document
            val desiredFilter = desired.partialFilterExpression?.toBsonDocument(BsonDocument::class.java, codecRegistry)

            return listOfNotNull(
                difference("keys", keysOf(buildKeys()), keysOf(existing["key"] as? Document)),
                difference("unique", desired.isUnique, existing["unique"] as? Boolean ?: false),
                difference("sparse", desired.isSparse, existing["sparse"] as? Boolean ?: false),
                difference(
                    "partialFilterExpression",
                    desiredFilter,
                    existingFilter?.toBsonDocument(BsonDocument::class.java, codecRegistry),
                ),
                // The server stores expireAfterSeconds as an int or a long
                difference(
                    "expireAfterSeconds",
                    desired.getExpireAfter(TimeUnit.SECONDS),
                    (existing["expireAfterSeconds"] as? Number)?.toLong(),
                ),
            )
        }

        private fun difference(option: String, defined: Any?, deployed: Any?): String? =
            if (defined == deployed) null else "$option: defined $defined, deployed $deployed"

        /** The key names in order with their direction or kind; 1 and 1.0 are the same direction. */
        private fun keysOf(key: Document?): List<Pair<String, Any?>> = key.orEmpty().map { (name, kind) ->
            name to ((kind as? Number)?.toInt() ?: kind)
        }

        private fun keyNamesOf(index: Document?): List<String>? = (index?.get("key") as? Document)?.keys?.toList()

        /**
         * Create this index on the given driver/collection.
         *
         * An existing index with this definition's name is kept, also when its options differ: then the
         * result carries the differences, for a warning, and only `recreateIndexes()` rebuilds it. Only an
         * index whose KEYS differ is dropped and re-created (see [reCreate]).
         */
        internal suspend fun create(driver: MonkoDriver, collection: String): EnsureResult = createWith(
            createIndex = { driver.createIndex(collection, buildKeys(), buildOptions()) },
            listIndexes = { driver.listIndexes(collection) },
            reCreate = { existing -> reCreate(driver, collection, existing) },
        )

        /** [create] with its database calls given, so its decisions can be tested on cue. */
        internal suspend fun createWith(
            createIndex: suspend () -> Unit,
            listIndexes: suspend () -> List<Document>,
            reCreate: suspend (existing: Document) -> EnsureResult,
        ): EnsureResult {
            return try {
                createIndex()
                EnsureResult.Ensured(repo, getEffectiveName(), getFieldPaths())
            } catch (e: CancellationException) {
                throw e
            } catch (e: MongoCommandException) {
                // Not primary, recovering, retryable: about the server, not the index, so thrown before anything else
                refusalOrThrow(e)

                // Index already exists with same name — check if it still matches what we want.
                try {
                    val existing = listIndexes().firstOrNull { it["name"] == getEffectiveName() }

                    when {
                        existing == null -> EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e)
                        // Other key NAMES: drop and recreate. Another direction is only reported.
                        keyNamesOf(existing) != fields -> reCreate(existing)
                        else -> EnsureResult.Kept(repo, getEffectiveName(), getFieldPaths(), differencesTo(existing))
                    }
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) {
                    EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), refusalOrThrow(e2))
                }
            } catch (e: Exception) {
                EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), refusalOrThrow(e))
            }
        }

        /**
         * Drops the index with this definition's name ([existing]) and creates this definition in its place.
         * When the server refuses the new index (a unique index over duplicate values, say), [existing] is put
         * back from its spec. Not cancellable once started, so a cancelled start cannot leave it in between.
         */
        internal suspend fun reCreate(driver: MonkoDriver, collection: String, existing: Document): EnsureResult =
            withContext(NonCancellable) {
                // Read again right before the drop: drop only if the index under our name still has the stale
                // keys. Another instance may have rebuilt it in the meantime; that one is kept.
                val current = driver.listIndexes(collection).firstOrNull { it["name"] == getEffectiveName() }
                if (current != null && keyNamesOf(current) != keyNamesOf(existing)) {
                    return@withContext EnsureResult.Kept(repo, getEffectiveName(), getFieldPaths(), differencesTo(current))
                }

                // Dropped by its STALE key pattern, not by name, so the server drops only an index that still has
                // those keys. One already gone (dropped by another instance starting at the same time) counts as
                // dropped (27).
                try {
                    driver.dropIndex(collection, existing["key"] as Document)
                } catch (e: MongoCommandException) {
                    afterFailedDrop(e)?.let { return@withContext it }
                }

                try {
                    driver.createIndex(collection, buildKeys(), buildOptions())
                    EnsureResult.ReCreated(repo, getEffectiveName(), getFieldPaths())
                } catch (e: Exception) {
                    afterFailedReCreate(existing, e) { restore(driver, collection, existing) }
                }
            }

        /** The result after the drop of the stale index failed with [e], or null when it was gone already (27). */
        internal fun afterFailedDrop(e: MongoCommandException): EnsureResult? = when (e.errorCode) {
            INDEX_NOT_FOUND -> null
            else -> EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), refusalOrThrow(e))
        }

        /**
         * After the index [existing] was dropped and its replacement failed with [e]: puts [existing] back through
         * [restore], so the collection keeps the index it had, and decides what is logged and what is thrown.
         */
        internal suspend fun afterFailedReCreate(
            existing: Document,
            e: Exception,
            restore: suspend () -> Document,
        ): EnsureResult {
            var restoredIndex: Document? = null
            var restoreError: Exception? = null

            try {
                restoredIndex = restore()
            } catch (r: Exception) {
                restoreError = r
            }

            // A failure that is not a refusal (the server went away) fails the ensure, after that attempt
            try {
                refusalOrThrow(e)
            } catch (notRefused: Exception) {
                throw notRefused.apply { restoreError?.let { addSuppressed(standIn(it)) } }
            }

            // Refused, and the old index could not be put back for a reason that is not a refusal either
            if (restoreError != null) {
                try {
                    refusalOrThrow(restoreError)
                } catch (notRefused: Exception) {
                    throw MonkoException(
                        "index ${existing["name"]} on ${repo.name} was dropped and could not be put back"
                    ).apply {
                        initCause(notRefused)
                        addSuppressed(standIn(e))
                    }
                }
            }

            return EnsureResult.Error(
                repo, getEffectiveName(), getFieldPaths(), e,
                restoredIndex = restoredIndex,
                restoreError = restoreError,
            )
        }

        /**
         * A stand-in for [e] that keeps its class and code but not its text: an E11000 quotes the duplicate value
         * (ULTRA-00300), and what is thrown here reaches the app-start log and the CLI.
         */
        private fun standIn(e: Exception): Exception = when (e) {
            is RuntimeException -> MonkoQueryException.of(collection = repo.name, operation = "createIndexes", error = e)
            else -> MonkoException("${e::class.simpleName} during createIndexes on '${repo.name}'")
        }

        /** Creates the index of [spec] (as `listIndexes` reports it) again, verbatim but `v` and `ns`. */
        internal suspend fun restore(driver: MonkoDriver, collection: String, spec: Document): Document {
            val clean = Document(spec).apply {
                remove("v")
                remove("ns")
            }
            driver.database.runCommand(Document("createIndexes", collection).append("indexes", listOf(clean)))
            return clean
        }
    }

    /** Result of an index ensure operation. */
    sealed class EnsureResult {
        abstract val repo: MonkoRepository<*>
        abstract val name: String
        abstract val fields: List<String>

        data class Ensured(
            override val repo: MonkoRepository<*>,
            override val name: String,
            override val fields: List<String>,
        ) : EnsureResult()

        data class Kept(
            override val repo: MonkoRepository<*>,
            override val name: String,
            override val fields: List<String>,
            /** How the kept index differs from its definition; not empty means it is kept anyway (a warning). */
            val differences: List<String> = emptyList(),
        ) : EnsureResult()

        data class ReCreated(
            override val repo: MonkoRepository<*>,
            override val name: String,
            override val fields: List<String>,
        ) : EnsureResult()

        data class Error(
            override val repo: MonkoRepository<*>,
            override val name: String,
            override val fields: List<String>,
            val error: Exception,
            /** The spec of the dropped index, put back after the server refused the re-create. */
            val restoredIndex: Document? = null,
            /** Why putting the dropped index back failed; the collection then has neither index (an ERROR). */
            val restoreError: Exception? = null,
        ) : EnsureResult() {
            /**
             * One line for the log: the error and, after a refused re-create, what became of the old index. The
             * class and the code, not the text: an E11000 quotes a stored value (ULTRA-00300).
             */
            fun describe(): String = codeOf(error) +
                    when {
                        restoredIndex != null -> "; the old index was put back"
                        restoreError != null -> "; putting the old index back FAILED, ${codeOf(restoreError)}"
                        else -> ""
                    }

            private fun codeOf(e: Exception) = "${e::class.simpleName}, code ${(e as? MongoException)?.code}"
        }
    }

    /** Builder for standard persistent indexes. */
    class PersistentIndexBuilder<T : Any> internal constructor(repo: MonkoRepository<T>) : BaseBuilder<T>(repo) {
        override val typePrefix = "persistent-"
    }

    /** Builder for unique indexes. */
    class UniqueIndexBuilder<T : Any> internal constructor(repo: MonkoRepository<T>) : BaseBuilder<T>(repo) {
        override val typePrefix = "unique-"
        private var isSparse: Boolean = false
        private var partialFilter: Bson? = null

        /**
         * When true, only documents that have the indexed field at all are included in the
         * index. Note: MongoDB's `sparse` only excludes documents where the field is *missing*;
         * documents with the field set to `null` are still indexed. To exclude null values too,
         * use [partial] with a `$type` or `$exists` filter.
         */
        fun sparse(value: Boolean = true) {
            isSparse = value
        }

        /** Returns whether this index is configured as sparse. */
        fun isSparse(): Boolean = isSparse

        /**
         * Restricts the index to documents matching [filter] (MongoDB partial filter expression).
         *
         * For opt-in deduplication patterns where a field is sometimes null and sometimes a
         * value, prefer this over [sparse] so that null values are excluded too. Example:
         * ```
         * partial(Document("dedupeKey", Document("\$type", "string")))
         * ```
         */
        fun partial(filter: Bson) {
            partialFilter = filter
        }

        /** Returns the partial filter expression, or null if none. */
        fun getPartialFilter(): Bson? = partialFilter

        override fun buildOptions(): IndexOptions {
            val opts = super.buildOptions().unique(true).sparse(isSparse)
            partialFilter?.let { opts.partialFilterExpression(it) }
            return opts
        }
    }

    /**
     * Builder for TTL indexes. MongoDB expires only documents whose indexed field holds a BSON Date; Slumber writes
     * none (a date type is an object, an epoch timestamp a number). So for an entity field use [fromEpochSeconds];
     * [field] only for a field that holds a BSON Date.
     */
    class TtlIndexBuilder<T : Any> internal constructor(repo: MonkoRepository<T>) : BaseBuilder<T>(repo) {
        companion object {
            /** The BSON Date field that [fromEpochSeconds] writes and indexes. */
            const val DATE_FIELD = "_ttl"
        }

        override val typePrefix = "ttl-"
        private var expireAfterSeconds: Long = 0

        /** The epoch-seconds field copied into [DATE_FIELD], or null. */
        internal var epochSecondsField: String? = null
            private set

        /**
         * Expires by [block], a field of epoch seconds: every insert and save of the repository writes its BSON
         * Date copy into [DATE_FIELD] (none while it is null), and this index covers [DATE_FIELD]. The default name
         * stays `ttl-<field>`. One per repository.
         */
        fun fromEpochSeconds(block: (MongoIterableExpr<T>) -> MongoPropertyPath<*, out Long?>) {
            check(getFieldPaths().isEmpty()) { "A TTL index covers one field" }
            epochSecondsField = block(repo.repoExpr).toFieldPath()
            addField(DATE_FIELD)
        }

        override fun defaultNameFields(): List<String> = epochSecondsField?.let { listOf(it) } ?: super.defaultNameFields()

        /** Set the TTL expiration. 0 means expire at the exact date stored in the field. */
        fun expireAfter(seconds: Long) {
            expireAfterSeconds = seconds
        }

        override fun buildOptions(): IndexOptions {
            return super.buildOptions().expireAfter(expireAfterSeconds, TimeUnit.SECONDS)
        }
    }

    private val indexes = mutableListOf<BaseBuilder<T>>()

    /** Get all index definitions. */
    fun getIndexDefinitions(): List<BaseBuilder<T>> = indexes.toList()

    /** Define a persistent (standard) index. */
    fun persistentIndex(block: PersistentIndexBuilder<T>.() -> Unit) {
        indexes.add(PersistentIndexBuilder(repo).apply(block))
    }

    /** Define a unique index. */
    fun uniqueIndex(block: UniqueIndexBuilder<T>.() -> Unit) {
        indexes.add(UniqueIndexBuilder(repo).apply(block))
    }

    /** Define a TTL index; see [TtlIndexBuilder]. */
    fun ttlIndex(block: TtlIndexBuilder<T>.() -> Unit) {
        val ttl = TtlIndexBuilder(repo).apply(block)

        if (ttl.epochSecondsField != null) {
            check(ttl.getFieldPaths().size == 1) { "A TTL index covers one field" }
            check(ttlSourceField() == null) { "One fromEpochSeconds TTL index per repository" }
        }

        indexes.add(ttl)
    }

    /** The epoch-seconds field of the [TtlIndexBuilder.fromEpochSeconds] index, or null. */
    internal fun ttlSourceField(): String? =
        indexes.firstNotNullOfOrNull { (it as? TtlIndexBuilder<*>)?.epochSecondsField }

    /** Create all defined indexes. */
    internal suspend fun create(driver: MonkoDriver, collection: String): List<EnsureResult> {
        return indexes.map { it.create(driver, collection) }
    }

    /** Validate defined indexes against actual indexes in the database. */
    internal suspend fun validate(driver: MonkoDriver, collection: String): VaultModels.IndexesInfo {
        val definitions = indexes
        val actual = driver.listIndexes(collection).filter { it["name"] != "_id_" }

        val healthy = definitions.filter { def -> actual.any { def.matches(it) } }
        val missing = definitions.filter { def -> actual.none { def.matches(it) } }
        val excess = actual.filter { idx -> definitions.none { it.matches(idx) } }

        return VaultModels.IndexesInfo(
            healthyIndexes = healthy.map { it.getIndexDetails() },
            missingIndexes = missing.map { it.getIndexDetails() },
            excessIndexes = excess.map {
                VaultModels.IndexInfo(
                    name = it["name"]?.toString() ?: "unknown",
                    type = "unknown",
                    fields = (it["key"] as? Document)?.keys?.toList() ?: emptyList(),
                )
            },
        )
    }
}
