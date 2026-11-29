package io.peekandpoke.karango.vault

import com.arangodb.ArangoCollectionAsync
import com.arangodb.ArangoDBException
import com.arangodb.entity.IndexEntity
import com.arangodb.entity.IndexType
import com.arangodb.model.PersistentIndexOptions
import com.arangodb.model.TtlIndexOptions
import io.peekandpoke.karango.aql.AqlIterableExpr
import io.peekandpoke.karango.aql.AqlPrinter.Companion.printQuery
import io.peekandpoke.karango.aql.AqlPropertyPath
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.VaultModels
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlin.time.Duration.Companion.milliseconds

/**
 * Index builder for [BaseRepository]s
 */
class KarangoIndexBuilder<T : Any>(private val repo: BaseRepository<T>) {

    companion object {
        /** ArangoDB: an index with this name or id already exists, with another definition. */
        private const val ERROR_DUPLICATE_IDENTIFIER = 1005

        /** ArangoDB: bad parameter; also what a second TTL index on a collection gets. */
        private const val ERROR_BAD_PARAMETER = 10

        /** ArangoDB: index not found. */
        private const val ERROR_INDEX_NOT_FOUND = 1212

        /** Index types [BaseBuilder.reCreate] can put back if the re-create fails. */
        private val restorableTypes = setOf(IndexType.persistent, IndexType.hash, IndexType.skiplist, IndexType.ttl)

        fun <T : Any> BaseBuilder<T>.matchesAny(indexes: Collection<IndexEntity>): Boolean {
            return indexes.toList().any { matches(it) }
        }

        fun <T : Any> BaseBuilder<T>.matchesNone(indexes: Collection<IndexEntity>): Boolean {
            return !matchesAny(indexes)
        }

        fun <T : Any> IndexEntity.matchesAny(definitions: Collection<BaseBuilder<T>>): Boolean {
            return definitions.toList().any { it.matches(this) }
        }

        fun <T : Any> IndexEntity.matchesNone(definitions: Collection<BaseBuilder<T>>): Boolean {
            return !matchesAny(definitions)
        }

        /** True when [index] has this definition's name and its full shape (see [BaseBuilder.hasShapeOf]). */
        fun <T : Any> BaseBuilder<T>.matches(index: IndexEntity): Boolean {
            return this.getEffectiveName() == index.name && hasShapeOf(index)
        }
    }

    sealed class EnsureResult {
        abstract val repo: Repository<*>
        abstract val name: String
        abstract val fields: List<String>

        fun qualifiedName() = "${repo.name}::$name"

        data class Ensured(
            override val repo: Repository<*>,
            val idx: IndexEntity,
        ) : EnsureResult() {
            override val name: String = idx.name
            override val fields: List<String> = idx.fields.toList()
        }

        data class Kept(
            override val repo: Repository<*>,
            val idx: IndexEntity,
        ) : EnsureResult() {
            override val name: String = idx.name
            override val fields: List<String> = idx.fields.toList()
        }

        data class ReCreated(
            override val repo: Repository<*>,
            val idx: IndexEntity,
            val old: IndexEntity,
        ) : EnsureResult() {
            override val name: String = idx.name
            override val fields: List<String> = idx.fields.toList()
        }

        data class Error(
            override val repo: BaseRepository<*>,
            override val name: String,
            override val fields: List<String>,
            val error: ArangoDBException,
            /** The dropped index, put back after the server refused the re-create. */
            val restoredIdx: IndexEntity? = null,
            /** Why putting the dropped index back failed; the collection then has neither index. */
            val restoreError: ArangoDBException? = null,
            /** False when trying again cannot change the outcome. */
            val retryable: Boolean = true,
        ) : EnsureResult() {
            /** One line for the log: the server's error and, after a refused re-create, what became of the old index. */
            fun describe(): String =
                "ErrNum: ${error.errorNum} ResponseCode: ${error.responseCode} " +
                        "Message: ${error.errorMessage ?: error.message}" +
                        when {
                            restoredIdx != null -> "; the old index '${restoredIdx.name}' was put back"
                            restoreError != null -> "; putting the old index back FAILED: " +
                                    (restoreError.errorMessage ?: restoreError.message)

                            else -> ""
                        }
        }
    }

    abstract class BaseBuilder<T : Any>(private val repo: BaseRepository<T>) {

        /**
         * The name given to the index. If not set a name will be created
         */
        private var name: String? = null

        /**
         * The fields included in the index.
         */
        private val _fields = mutableListOf<AqlPropertyPath<*, *>>()

        /**
         * Get the effective index name
         */
        abstract fun getEffectiveName(): String

        /**
         * Get details of the built index
         */
        abstract fun getIndexDetails(): VaultModels.IndexInfo

        /** Ensures this definition's index on the collection; the server may hand back an existing one. */
        protected abstract suspend fun ArangoCollectionAsync.ensureIndex(): IndexEntity

        /** The error numbers by which the server refuses this definition because of an existing index. */
        protected open val conflictErrors: Set<Int> = setOf(ERROR_DUPLICATE_IDENTIFIER)

        /**
         * How the type and the options of [index] differ from this definition, empty when they do not. An
         * option left unset, by the definition or in the server's report, is compared as the server default.
         */
        protected abstract fun optionDifferencesTo(index: IndexEntity): List<String>

        /** How the fields, type and options of [index] differ from this definition. The name is not compared. */
        fun differencesTo(index: IndexEntity): List<String> =
            listOfNotNull(difference("fields", getFieldPaths(), index.fields.toList())) + optionDifferencesTo(index)

        /** True when [index] has this definition's fields, type and options. The name is not compared. */
        fun hasShapeOf(index: IndexEntity): Boolean = differencesTo(index).isEmpty()

        protected fun difference(option: String, defined: Any?, deployed: Any?): String? =
            if (defined == deployed) null else "$option: defined $defined, deployed $deployed"

        /**
         * Sets a custom name for the index
         */
        fun name(name: String) {
            this.name = name
        }

        /**
         * Creates the index.
         *
         * An existing index with this definition's name is kept when it has this definition's shape, and
         * dropped and re-created when it does not.
         */
        internal suspend fun create(): EnsureResult {
            val effectiveName = getEffectiveName()
            val coll = repo.getArangoCollection()

            val ensured = try {
                // We try to set the index
                coll.ensureIndex()
            } catch (e: ArangoDBException) {
                if (e.errorNum !in conflictErrors) {
                    return error(e)
                }

                // Is there an index with our name that is in the way?
                val existing = coll.indexes.await().firstOrNull { it.name == effectiveName }
                    ?: return error(e)

                return when (hasShapeOf(existing)) {
                    true -> EnsureResult.Kept(repo = repo, idx = existing)
                    false -> reCreate(existing)
                }
            }

            // The server hands back an EXISTING index when it deems the definition equal, comparing only
            // part of the options (not deduplicate, estimates, cacheEnabled, storedValues). An index with
            // our name that differs in those is re-created. One under another name is left alone.
            val differences = differencesTo(ensured)

            return when {
                ensured.name != effectiveName || differences.isEmpty() -> EnsureResult.Ensured(repo = repo, idx = ensured)
                // Just created, yet not as defined: the server does not apply an option; a rebuild would loop
                ensured.isNewlyCreated == true -> notApplied(ensured, differences)
                else -> reCreate(ensured)
            }
        }

        /**
         * Drops [existing] and creates this definition's index in its place. When the server refuses the new
         * index (a unique index over duplicate values, say), [existing] is put back from its reported shape.
         */
        internal suspend fun reCreate(existing: IndexEntity): EnsureResult {
            val coll = repo.getArangoCollection()

            if (existing.type !in restorableTypes) {
                return error(
                    ArangoDBException(
                        "Index '${existing.name}' of type ${existing.type} is in the way; it is not dropped, " +
                                "as it could not be put back if the new index were refused"
                    ),
                    retryable = false,
                )
            }

            // Drop the clashing index. One already gone (dropped by another instance starting at the same
            // time) counts as dropped.
            try {
                coll.deleteIndex(existing.id).await()
            } catch (e: ArangoDBException) {
                if (e.errorNum != ERROR_INDEX_NOT_FOUND) return error(e)
            }

            // Wait for the index actually being deleted on the cluster
            delay(1000.milliseconds)

            val created = try {
                coll.ensureIndex()
            } catch (e: ArangoDBException) {
                // Refused: put the dropped index back, so the collection keeps the index it had
                return try {
                    error(e, restoredIdx = coll.restore(existing), retryable = false)
                } catch (restoreError: ArangoDBException) {
                    error(e, restoreError = restoreError)
                }
            }

            val differences = differencesTo(created)

            return when (differences.isEmpty()) {
                true -> EnsureResult.ReCreated(repo = repo, idx = created, old = existing)
                false -> notApplied(created, differences)
            }
        }

        /** Creates [old] again, from the shape the server reported for it. */
        private suspend fun ArangoCollectionAsync.restore(old: IndexEntity): IndexEntity = when (old.type) {
            IndexType.ttl -> ensureTtlIndex(
                old.fields,
                TtlIndexOptions().name(old.name).expireAfter(old.expireAfter),
            ).await()

            else -> ensurePersistentIndex(
                old.fields,
                PersistentIndexOptions().name(old.name)
                    .unique(old.unique).sparse(old.sparse).deduplicate(old.deduplicate)
                    .estimates(old.estimates).cacheEnabled(old.cacheEnabled)
                    .apply { old.storedValues?.takeIf { it.isNotEmpty() }?.let { storedValues(*it.toTypedArray()) } },
            ).await()
        }

        /** The server keeps [index] other than defined; reported once instead of rebuilt on every start. */
        private fun notApplied(index: IndexEntity, differences: List<String>) = error(
            ArangoDBException(
                "The server keeps index '${index.name}' other than defined (${differences.joinToString("; ")})"
            ),
            retryable = false,
        )

        private fun error(
            e: ArangoDBException,
            restoredIdx: IndexEntity? = null,
            restoreError: ArangoDBException? = null,
            retryable: Boolean = true,
        ) = EnsureResult.Error(
            repo = repo,
            name = getEffectiveName(),
            fields = getFieldPaths(),
            error = e,
            restoredIdx = restoredIdx,
            restoreError = restoreError,
            retryable = retryable,
        )

        /**
         * Add a field to the index
         */
        fun field(block: AqlIterableExpr<T>.() -> AqlPropertyPath<*, *>) {
            _fields.add(
                repo.repoExpr.block()
            )
        }

        /**
         * Returns printed paths of all index fields
         */
        fun getFieldPaths() = _fields.mapNotNull { path -> path.dropRoot() }
            .map { it.printQuery().replace("`", "") }

        protected fun getEffectiveName(prefix: String): String {
            val unclean = name ?: "$prefix${getFieldPaths().joinToString("-")}"

            return unclean
                .replace("`", "")
                .replace(".", "_")
                .replace("[*]", "")
                .trim()
        }
    }

    /**
     * Builder for persistent indexes
     */
    class PersistentIndexBuilder<T : Any> internal constructor(repo: BaseRepository<T>) : BaseBuilder<T>(repo) {

        private var options = PersistentIndexOptions()

        override fun getEffectiveName(): String = getEffectiveName("persistent-")

        override fun getIndexDetails() = VaultModels.IndexInfo(
            name = getEffectiveName(),
            type = "persistent",
            fields = getFieldPaths(),
        )

        override suspend fun ArangoCollectionAsync.ensureIndex(): IndexEntity =
            ensurePersistentIndex(getFieldPaths(), options.name(getEffectiveName())).await()

        override fun optionDifferencesTo(index: IndexEntity): List<String> = listOfNotNull(
            // hash and skiplist are legacy names of the persistent index
            difference(
                "type",
                IndexType.persistent,
                index.type.takeUnless { it in setOf(IndexType.hash, IndexType.skiplist) } ?: IndexType.persistent,
            ),
            difference("unique", options.unique ?: false, index.unique ?: false),
            difference("sparse", options.sparse ?: false, index.sparse ?: false),
            difference("deduplicate", options.deduplicate ?: true, index.deduplicate ?: true),
            difference("estimates", options.estimates ?: true, index.estimates ?: true),
            difference("cacheEnabled", options.cacheEnabled ?: false, index.cacheEnabled ?: false),
            difference("storedValues", options.storedValues.orEmpty().toList(), index.storedValues.orEmpty().toList()),
        )

        /**
         * Use this to set index options. An option left unset is the server default (unique, sparse,
         * cacheEnabled false; deduplicate, estimates true); a deployed index is compared on that basis.
         *
         * See [PersistentIndexOptions]
         */
        fun options(block: PersistentIndexOptions.() -> Unit) {
            options.block()
        }
    }

    /**
     * Builder for TTL indexes
     */
    class TtlIndexBuilder<T : Any> internal constructor(repo: BaseRepository<T>) : BaseBuilder<T>(repo) {

        private var options = TtlIndexOptions()

        override fun getEffectiveName(): String = getEffectiveName("ttl-")

        override fun getIndexDetails() = VaultModels.IndexInfo(
            name = getEffectiveName(),
            type = "ttl",
            fields = getFieldPaths(),
        )

        // A changed TTL is refused as a second TTL index (ERROR_BAD_PARAMETER), not as a name clash
        override val conflictErrors = setOf(ERROR_DUPLICATE_IDENTIFIER, ERROR_BAD_PARAMETER)

        override suspend fun ArangoCollectionAsync.ensureIndex(): IndexEntity =
            ensureTtlIndex(getFieldPaths(), options.name(getEffectiveName())).await()

        override fun optionDifferencesTo(index: IndexEntity): List<String> = listOfNotNull(
            difference("type", IndexType.ttl, index.type),
            difference("expireAfter", options.expireAfter ?: 0, index.expireAfter ?: 0),
        )

        /**
         * Use this to set index options.
         *
         * See [TtlIndexOptions]
         */
        fun options(block: TtlIndexOptions.() -> TtlIndexOptions) {
            options = options.block()
        }
    }

    /** Built indexes */
    private val _indexes = mutableListOf<BaseBuilder<T>>()

    /** Get all index definitions */
    fun getIndexDefinitions(): List<BaseBuilder<T>> = _indexes.toList()

    /**
     * Creates all registered indexes
     */
    internal suspend fun create(): List<EnsureResult> {
        return _indexes.map { it.create() }
    }

    /**
     * Registers a persistent index.
     *
     * See https://www.arangodb.com/docs/stable/indexing-persistent.html
     */
    fun persistentIndex(block: PersistentIndexBuilder<T>.() -> Unit) {
        _indexes.add(
            PersistentIndexBuilder(repo).apply(block)
        )
    }

    /**
     * Ensures a ttl index
     *
     * See https://www.arangodb.com/docs/stable/http/indexes-ttl.html
     */
    fun ttlIndex(block: TtlIndexBuilder<T>.() -> Unit) {
        _indexes.add(
            TtlIndexBuilder(repo)
                .apply {
                    options {
                        expireAfter(0)
                    }
                }.apply(
                    block
                )
        )
    }
}
