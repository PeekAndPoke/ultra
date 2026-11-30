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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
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
        internal const val ERROR_INDEX_NOT_FOUND = 1212

        /** ArangoDB: unique constraint violated, e.g. a unique index over duplicate values. */
        private const val ERROR_UNIQUE_CONSTRAINT_VIOLATED = 1210

        /** Why a TTL definition is refused when another TTL index is there. */
        private const val SECOND_TTL_INDEX = "another TTL index exists; ArangoDB allows one per collection"

        /** Errors by which the data or the definition refuse an index; trying again cannot help. */
        private val refusals = setOf(ERROR_UNIQUE_CONSTRAINT_VIOLATED, ERROR_BAD_PARAMETER)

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
            /** How the kept index differs from its definition; not empty means it is kept anyway (a warning). */
            val differences: List<String> = emptyList(),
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
            /** Why putting the dropped index back failed; the collection then has neither index (an ERROR). */
            val restoreError: ArangoDBException? = null,
            /** False when trying again cannot change the outcome (the data or the definition refuses it). */
            val retryable: Boolean = true,
            /** Why, when the builder itself refused (no server error); never server text. */
            val reason: String? = null,
        ) : EnsureResult() {
            /**
             * One line for the log: the codes of the error and, after a refused re-create, what became of the
             * old index. Codes only, never the server's text: a 1210 quotes the conflicting key (ULTRA-00300).
             */
            fun describe(): String =
                (reason ?: "ErrNum: ${error.errorNum} ResponseCode: ${error.responseCode}") +
                        when {
                            restoredIdx != null -> "; the old index '${restoredIdx.name}' was put back"
                            restoreError != null -> "; putting the old index back FAILED, " +
                                    "ErrNum: ${restoreError.errorNum} ResponseCode: ${restoreError.responseCode}"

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
         * An existing index with this definition's name is kept, also when its type or options differ: then
         * the result carries the differences, for a warning, and only `recreateIndexes()` rebuilds it. Only
         * an index whose FIELDS differ, refused as a name clash (1005), is dropped and re-created ([reCreate]).
         */
        internal suspend fun create(): EnsureResult {
            val effectiveName = getEffectiveName()
            val coll = repo.getArangoCollection()

            val ensured = try {
                // We try to set the index
                coll.ensureIndex()
            } catch (e: ArangoDBException) {
                // A refusal by the data or the definition (a unique index over duplicates, say) is final
                if (e.errorNum !in conflictErrors) {
                    return error(e, retryable = e.errorNum !in refusals)
                }

                // Is there an index with our name that is in the way?
                val existing = coll.indexes.await().firstOrNull { it.name == effectiveName }
                    ?: return when (e.errorNum) {
                        // No TTL index of our name, so another one is there (a TTL whose field, and so its
                        // default name, changed): final, and the log says why
                        ERROR_BAD_PARAMETER -> error(e, retryable = false, reason = SECOND_TTL_INDEX)
                        else -> error(e, retryable = e.errorNum !in refusals)
                    }

                return when {
                    // Other fields, refused as a name clash: rebuilt, as it always was
                    e.errorNum == ERROR_DUPLICATE_IDENTIFIER && getFieldPaths() != existing.fields.toList() ->
                        reCreate(existing)
                    // Anything else (other options, or a second TTL index): kept, with the differences
                    else -> kept(existing)
                }
            }

            // The server hands back an EXISTING index when it deems the definition equal, comparing only
            // part of the options (not deduplicate, estimates, cacheEnabled, storedValues). One under another
            // name is left alone; one with our name that differs is kept, with the differences.
            return when (ensured.name == effectiveName && !hasShapeOf(ensured)) {
                true -> kept(ensured)
                false -> EnsureResult.Ensured(repo = repo, idx = ensured)
            }
        }

        private fun kept(existing: IndexEntity) =
            EnsureResult.Kept(repo = repo, idx = existing, differences = differencesTo(existing))

        /**
         * Drops [existing] and creates this definition's index in its place. When the server refuses the new
         * index (a unique index over duplicate values, say), [existing] is put back from its reported shape.
         * Not cancellable once started, so a cancelled start cannot leave the collection between the two.
         */
        internal suspend fun reCreate(existing: IndexEntity): EnsureResult = withContext(NonCancellable) {
            val coll = repo.getArangoCollection()

            if (existing.type !in restorableTypes) {
                val reason = "Index '${existing.name}' of type ${existing.type} is in the way; it is not dropped, " +
                        "as it could not be put back if the new index were refused"
                return@withContext error(ArangoDBException(reason), retryable = false, reason = reason)
            }

            // Drop the clashing index. One already gone (dropped by another instance starting at the same
            // time) counts as dropped.
            try {
                coll.deleteIndex(existing.id).await()
            } catch (e: ArangoDBException) {
                if (e.errorNum != ERROR_INDEX_NOT_FOUND) return@withContext error(e)
            }

            // Wait for the index actually being deleted on the cluster
            delay(1000.milliseconds)

            try {
                EnsureResult.ReCreated(repo = repo, idx = coll.ensureIndex(), old = existing)
            } catch (e: ArangoDBException) {
                // Failed: put the dropped index back, so the collection keeps the index it had. A refusal by the
                // data or the definition is final; anything else (a timeout, say) is tried again, and so is a
                // failed restore (the retry is then a plain create of the new definition).
                try {
                    error(e, restoredIdx = coll.restore(existing), retryable = e.errorNum !in refusals)
                } catch (restoreError: ArangoDBException) {
                    error(e, restoreError = restoreError)
                }
            }
        }

        /** Creates [old] again, from the shape the server reported for it. */
        internal suspend fun ArangoCollectionAsync.restore(old: IndexEntity): IndexEntity = when (old.type) {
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

        private fun error(
            e: ArangoDBException,
            restoredIdx: IndexEntity? = null,
            restoreError: ArangoDBException? = null,
            retryable: Boolean = true,
            reason: String? = null,
        ) = EnsureResult.Error(
            repo = repo,
            name = getEffectiveName(),
            fields = getFieldPaths(),
            error = e,
            restoredIdx = restoredIdx,
            restoreError = restoreError,
            retryable = retryable,
            reason = reason,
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
            // ArangoDB 3.12 keeps estimates on for a unique index whatever it is asked (probed); not a difference
            difference("estimates", options.estimates ?: true, index.estimates ?: true)
                .takeUnless { options.unique == true },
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
