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
        ) : EnsureResult()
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

        /**
         * Function that created the index
         */
        internal abstract suspend fun create(): EnsureResult

        /**
         * True when [index] has the type and the options of this definition. An option left unset, by the
         * definition or in the server's report, is compared as the server default.
         */
        protected abstract fun hasOptionsOf(index: IndexEntity): Boolean

        /** True when [index] has this definition's fields, type and options. The name is not compared. */
        fun hasShapeOf(index: IndexEntity): Boolean =
            getFieldPaths() == index.fields.toList() && hasOptionsOf(index)

        /**
         * Sets a custom name for the index
         */
        fun name(name: String) {
            this.name = name
        }

        /**
         * Internal helper for creating indexes.
         *
         * An existing index with [effectiveName] is kept when it has this definition's shape, and dropped
         * and re-created when it does not. [conflictErrors] are the error numbers by which the server
         * refuses a definition because of such an index.
         */
        protected suspend fun createHelper(
            effectiveName: String,
            effectiveFields: List<String>,
            conflictErrors: Set<Int> = setOf(ERROR_DUPLICATE_IDENTIFIER),
            creator: suspend ArangoCollectionAsync.() -> IndexEntity,
        ): EnsureResult {
            val coll = repo.getArangoCollection()

            val ensured = try {
                // We try to set the index
                coll.creator()
            } catch (e: ArangoDBException) {
                // When it does not work we create an intermediate error result
                val error = EnsureResult.Error(repo = repo, name = effectiveName, fields = effectiveFields, error = e)

                if (e.errorNum !in conflictErrors) {
                    return error
                }

                // Is there an index with our name that is in the way?
                val existing = coll.indexes.await().firstOrNull { it.name == effectiveName }
                    ?: return error

                return when (hasShapeOf(existing)) {
                    true -> EnsureResult.Kept(repo = repo, idx = existing)
                    false -> reCreate(coll, existing, effectiveName, effectiveFields, creator)
                }
            }

            // The server hands back an EXISTING index when it deems the definition equal, comparing only
            // part of the options (not deduplicate, estimates, cacheEnabled, storedValues). An index with
            // our name that differs in those is re-created. One under another name is left alone.
            return when (ensured.name == effectiveName && !hasShapeOf(ensured)) {
                true -> reCreate(coll, ensured, effectiveName, effectiveFields, creator)
                false -> EnsureResult.Ensured(repo = repo, idx = ensured)
            }
        }

        private suspend fun reCreate(
            coll: ArangoCollectionAsync,
            existing: IndexEntity,
            effectiveName: String,
            effectiveFields: List<String>,
            creator: suspend ArangoCollectionAsync.() -> IndexEntity,
        ): EnsureResult {
            // Drop the clashing index and try to re-create the index
            coll.deleteIndex(existing.id).await()

            // Wait for the index actually being deleted on the cluster
            delay(1000.milliseconds)

            return try {
                EnsureResult.ReCreated(repo = repo, idx = coll.creator(), old = existing)
            } catch (e: ArangoDBException) {
                // Still did not work :(
                EnsureResult.Error(repo = repo, name = effectiveName, fields = effectiveFields, error = e)
            }
        }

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

        override suspend fun create(): EnsureResult {

            val name = getEffectiveName()
            val fields = getFieldPaths()

            options.name(name)

            return createHelper(name, fields) {
                ensurePersistentIndex(fields, options).await()
            }
        }

        override fun hasOptionsOf(index: IndexEntity): Boolean =
            // hash and skiplist are legacy names of the persistent index
            index.type in setOf(IndexType.persistent, IndexType.hash, IndexType.skiplist) &&
                    (options.unique ?: false) == (index.unique ?: false) &&
                    (options.sparse ?: false) == (index.sparse ?: false) &&
                    (options.deduplicate ?: true) == (index.deduplicate ?: true) &&
                    (options.estimates ?: true) == (index.estimates ?: true) &&
                    (options.cacheEnabled ?: false) == (index.cacheEnabled ?: false) &&
                    options.storedValues.orEmpty().toList() == index.storedValues.orEmpty().toList()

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
     * Builder for persistent indexes
     */
    class TtlIndexBuilder<T : Any> internal constructor(repo: BaseRepository<T>) : BaseBuilder<T>(repo) {

        private var options = TtlIndexOptions()

        override fun getEffectiveName(): String = getEffectiveName("ttl-")

        override fun getIndexDetails() = VaultModels.IndexInfo(
            name = getEffectiveName(),
            type = "ttl",
            fields = getFieldPaths(),
        )

        override suspend fun create(): EnsureResult {

            val name = getEffectiveName()
            val fields = getFieldPaths()

            options.name(name)

            // A changed TTL is refused as a second TTL index (ERROR_BAD_PARAMETER), not as a name clash
            return createHelper(name, fields, setOf(ERROR_DUPLICATE_IDENTIFIER, ERROR_BAD_PARAMETER)) {
                ensureTtlIndex(fields, options).await()
            }
        }

        override fun hasOptionsOf(index: IndexEntity): Boolean =
            index.type == IndexType.ttl && (options.expireAfter ?: 0) == (index.expireAfter ?: 0)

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
