package io.peekandpoke.monko

import com.mongodb.MongoClientSettings
import com.mongodb.MongoCommandException
import com.mongodb.client.model.IndexOptions
import io.peekandpoke.monko.lang.MongoIterableExpr
import io.peekandpoke.monko.lang.MongoPropertyPath
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.vault.VaultModels
import org.bson.BsonDocument
import org.bson.Document
import org.bson.codecs.configuration.CodecRegistry
import org.bson.conversions.Bson
import java.util.concurrent.TimeUnit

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
 *         field { it.expiresAt }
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

    private companion object {
        /** Encodes the partial filters for comparison; holds the codecs for the values inside them. */
        val codecRegistry: CodecRegistry = MongoClientSettings.getDefaultCodecRegistry()

        /** MongoDB: IndexNotFound. */
        const val INDEX_NOT_FOUND = 27
    }

    /** Base builder for all index types. */
    abstract class BaseBuilder<T : Any>(private val repo: MonkoRepository<T>) {

        private val fields = mutableListOf<String>()
        private var customName: String? = null

        /** The type prefix for auto-generated index names. */
        protected abstract val typePrefix: String

        /** Add a field to this index using a type-safe property path. */
        fun field(block: (MongoIterableExpr<T>) -> MongoPropertyPath<*, *>) {
            fields.add(block(repo.repoExpr).toFieldPath())
        }

        /** Set a custom name for this index. */
        fun name(name: String) {
            customName = name
        }

        /** Get the field paths for this index. */
        fun getFieldPaths(): List<String> = fields.toList()

        /** Get the effective index name (custom or auto-generated). */
        fun getEffectiveName(): String {
            val raw = customName ?: "$typePrefix${fields.joinToString("-")}"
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
            return existingName == getEffectiveName() && !differsFrom(existing)
        }

        /**
         * True when [existing] differs from this definition in fields, uniqueness, sparse, partial-filter
         * expression or TTL. An absent flag is false, as MongoDB does not store a false one. Used to decide
         * whether to drop and recreate.
         */
        private fun differsFrom(existing: Document): Boolean {
            val existingKeys = (existing["key"] as? Document)?.keys?.toList() ?: emptyList()
            if (existingKeys != fields) return true

            val desired = buildOptions()
            if ((existing["unique"] as? Boolean ?: false) != (desired.isUnique)) return true
            if ((existing["sparse"] as? Boolean ?: false) != (desired.isSparse)) return true

            val existingFilter = existing["partialFilterExpression"] as? Document
            val desiredFilter = desired.partialFilterExpression?.toBsonDocument(BsonDocument::class.java, codecRegistry)
            if ((existingFilter?.toBsonDocument(BsonDocument::class.java, codecRegistry)) != desiredFilter) return true

            // The server stores expireAfterSeconds as an int or a long
            val existingTtl = (existing["expireAfterSeconds"] as? Number)?.toLong()
            if (existingTtl != desired.getExpireAfter(TimeUnit.SECONDS)) return true

            return false
        }

        /** Create this index on the given driver/collection. */
        internal suspend fun create(driver: MonkoDriver, collection: String): EnsureResult {
            return try {
                driver.createIndex(collection, buildKeys(), buildOptions())
                EnsureResult.Ensured(repo, getEffectiveName(), getFieldPaths())
            } catch (e: MongoCommandException) {
                // Index already exists with same name — check if it still matches what we want.
                try {
                    val indexes = driver.listIndexes(collection)
                    val existing = indexes.firstOrNull { it["name"] == getEffectiveName() }

                    if (existing != null) {
                        if (!differsFrom(existing)) {
                            EnsureResult.Kept(repo, getEffectiveName(), getFieldPaths())
                        } else {
                            // Fields, uniqueness, sparse, partial filter or TTL differ — drop and recreate.
                            reCreate(driver, collection, existing)
                        }
                    } else {
                        EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e)
                    }
                } catch (e2: Exception) {
                    EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e2)
                }
            } catch (e: Exception) {
                EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e)
            }
        }

        /**
         * Drops the index with this definition's name ([existing]) and creates this definition in its place.
         * When the server refuses the new index (a unique index over duplicate values, say), [existing] is put
         * back from its spec.
         */
        internal suspend fun reCreate(driver: MonkoDriver, collection: String, existing: Document): EnsureResult {
            // One already gone (dropped by another instance starting at the same time) counts as dropped
            try {
                driver.dropIndex(collection, getEffectiveName())
            } catch (e: MongoCommandException) {
                if (e.errorCode != INDEX_NOT_FOUND) return EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e)
            }

            try {
                driver.createIndex(collection, buildKeys(), buildOptions())
            } catch (e: Exception) {
                // Refused: put the dropped index back, so the collection keeps the index it had
                val spec = Document(existing).apply {
                    remove("v")
                    remove("ns")
                }

                return try {
                    driver.database.runCommand(Document("createIndexes", collection).append("indexes", listOf(spec)))
                    EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e, restoredIndex = spec)
                } catch (restoreError: Exception) {
                    EnsureResult.Error(repo, getEffectiveName(), getFieldPaths(), e, restoreError = restoreError)
                }
            }

            // Created; the server keeps what it was given, but say so when it does not
            val created = driver.listIndexes(collection).firstOrNull { it["name"] == getEffectiveName() }

            return when (created != null && !differsFrom(created)) {
                true -> EnsureResult.ReCreated(repo, getEffectiveName(), getFieldPaths())
                false -> EnsureResult.Error(
                    repo, getEffectiveName(), getFieldPaths(),
                    IllegalStateException("The server keeps index '${getEffectiveName()}' other than defined: $created"),
                )
            }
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
            /** Why putting the dropped index back failed; the collection then has neither index. */
            val restoreError: Exception? = null,
        ) : EnsureResult() {
            /** One line for the log: the error and, after a refused re-create, what became of the old index. */
            fun describe(): String = (error.message ?: error.toString()) +
                    when {
                        restoredIndex != null -> "; the old index was put back"
                        restoreError != null -> "; putting the old index back FAILED: ${restoreError.message}"
                        else -> ""
                    }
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

    /** Builder for TTL indexes. */
    class TtlIndexBuilder<T : Any> internal constructor(repo: MonkoRepository<T>) : BaseBuilder<T>(repo) {
        override val typePrefix = "ttl-"
        private var expireAfterSeconds: Long = 0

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

    /** Define a TTL index. */
    fun ttlIndex(block: TtlIndexBuilder<T>.() -> Unit) {
        indexes.add(TtlIndexBuilder(repo).apply(block))
    }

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
