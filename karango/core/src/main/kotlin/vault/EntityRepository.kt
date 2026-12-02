package io.peekandpoke.karango.vault

import com.arangodb.ArangoDBException
import com.arangodb.entity.CollectionType
import com.arangodb.entity.IndexType
import com.arangodb.model.CollectionCreateOptions
import io.peekandpoke.karango.KarangoCursor
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.aql.AS
import io.peekandpoke.karango.aql.AqlStatementBuilderImpl
import io.peekandpoke.karango.aql.AqlTerminalExpr
import io.peekandpoke.karango.aql.COUNT
import io.peekandpoke.karango.aql.DOCUMENT
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.IN
import io.peekandpoke.karango.aql.INSERT
import io.peekandpoke.karango.aql.INTO
import io.peekandpoke.karango.aql.LET
import io.peekandpoke.karango.aql.REMOVE
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.aql.UPSERT_REPLACE
import io.peekandpoke.karango.aql.aql
import io.peekandpoke.karango.vault.KarangoIndexBuilder.Companion.matchesAny
import io.peekandpoke.karango.vault.KarangoIndexBuilder.Companion.matchesNone
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.BatchInsertRepository
import io.peekandpoke.ultra.vault.Cursor
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultModels
import io.peekandpoke.ultra.vault.firstOrNull
import io.peekandpoke.ultra.vault.keyIn
import io.peekandpoke.ultra.vault.keyInForRemove
import io.peekandpoke.ultra.vault.map
import io.peekandpoke.ultra.vault.requireValidIds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

/** Arango errors after which a remove reports count 0: document not found (1202). */
private val nothingRemovedErrorNums = setOf(1202)

/**
 * Full-featured ArangoDB repository with CRUD operations, batch inserts, hooks, and index management.
 *
 * Extend this class and provide a collection name, stored type, and driver.
 * Override [KarangoIndexBuilder.buildIndexes] to define persistent and TTL indexes.
 *
 * Lifecycle hooks ([Hooks.OnBeforeSave], [Hooks.OnAfterSave], [Hooks.OnAfterDelete]) are called on insert, save,
 * and `remove(entity)`; the after-delete hooks only when something was deleted.
 */
abstract class EntityRepository<T : Any>(
    name: String,
    storedType: TypeRef<T>,
    driver: KarangoDriver,
    private val hooks: Hooks<T> = Hooks.empty(),
) : BaseRepository<T>(name = name, storedType = storedType, driver = driver),
    BatchInsertRepository<T> {

    override fun getHooks(): Hooks<T> = hooks

    override suspend fun ensureRepository() {
        driver.ensureEntityCollection(
            name = name,
            options = modifyCollectionCreationOptions(
                CollectionCreateOptions().type(CollectionType.DOCUMENT)
            ),
        )
    }

    override suspend fun getStats(): VaultModels.RepositoryStats {
        val info = getArangoCollection().info.await()

        val figuresResponse = driver.utils.getRepositoryFigures(name)

        @Suppress("UNCHECKED_CAST")
        val figures = figuresResponse["figures"] as? Map<String, *>

        @Suppress("UNCHECKED_CAST")
        val indexes = figures?.get("indexes") as? Map<String, *>

        val docCount = (figuresResponse["count"] as? Number)?.toLong()
        val docTotalSize = (figures?.get("documentsSize") as? Number)?.toLong()

        val docAvgSize: Long? = run {
            if (docTotalSize == null || docCount == null || docCount <= 0L) {
                null
            } else {
                docTotalSize / docCount
            }
        }

        // Deprecated by driver 7.28 as "removed in ArangoDB 4.0"; still reported by the 3.x servers we run.
        @Suppress("DEPRECATION")
        val status = info.status.name

        return VaultModels.RepositoryStats(
            type = info.type.name,
            isSystem = info.isSystem,
            status = status,
            storage = VaultModels.RepositoryStats.Storage(
                count = docCount,
                totalSize = docTotalSize,
                avgSize = docAvgSize,
            ),
            indexes = VaultModels.RepositoryStats.Indexes(
                count = (indexes?.get("count") as? Number)?.toLong(),
                totalSize = (indexes?.get("size") as? Number)?.toLong(),
            ),
            custom = listOf(
                VaultModels.RepositoryStats.Custom.of(
                    name = "Cache",
                    entries = mapOf(
                        "Enabled" to figuresResponse["cacheEnabled"] as? Boolean,
                        "In Use" to figuresResponse["cacheInUse"] as? Boolean,
                        "Size" to (figures?.get("cacheSize") as? Number)?.toInt(),
                        "Usage" to (figures?.get("cacheUsage") as? Number)?.toInt(),
                    )
                ),
                VaultModels.RepositoryStats.Custom.of(
                    name = "Read / Write",
                    entries = mapOf(
                        "Write Concern" to figuresResponse["writeConcern"] as? String,
                        "WaitFor Sync" to info.waitForSync,
                    )
                )
            ),
        )
    }

    override suspend fun validateIndexes(): VaultModels.IndexesInfo {

        val definitions = KarangoIndexBuilder(this).apply { buildIndexes() }.getIndexDefinitions()

        val indexes = getArangoCollection().indexes.await().filter { it.type != IndexType.primary }

        val health = definitions.filter { definition -> definition.matchesAny(indexes) }
        val missing = definitions.filter { definition -> definition.matchesNone(indexes) }
        val excess = indexes.filter { index -> index.matchesNone(definitions) }

        if (missing.isEmpty() && excess.isEmpty()) {
            driver.log.info("[OK] Indexes for repo $name are set up properly")
        } else {
            driver.log.warning("[FAILED] Checking repo $name with ${definitions.size} index definitions")

            missing.forEach { definition ->
                val name = "$name::${definition.getEffectiveName()}"
                // One with our name that differs: say how
                val differences = indexes.firstOrNull { it.name == definition.getEffectiveName() }
                    ?.let { definition.differencesTo(it) }
                    ?.let { " (deployed with our name, but ${it.joinToString("; ")})" }
                    ?: ""
                driver.log.warning(
                    "[MISSING] Index $name with fields ${definition.getFieldPaths()} is missing$differences"
                )
            }

            excess.forEach {
                val name = "$name::${it.name}"
                driver.log.warning("[EXCESS] Index $name with fields ${it.fields} is not defined")
            }
        }

        return VaultModels.IndexesInfo(
            healthyIndexes = health.map { it.getIndexDetails() },
            missingIndexes = missing.map { it.getIndexDetails() },
            excessIndexes = excess.map {
                VaultModels.IndexInfo(
                    name = it.name,
                    type = it.type.name,
                    fields = it.fields.toList(),
                )
            }
        )
    }

    override suspend fun ensureIndexes() {
        val maxAttempts = 3
        var attempt = 0
        var definitions = KarangoIndexBuilder(this).apply { buildIndexes() }.getIndexDefinitions()

        while (definitions.isNotEmpty() && attempt++ < maxAttempts) {
            // Only a definition whose result was a retryable Error is tried again; a final result is not re-run
            val again = mutableListOf<KarangoIndexBuilder.BaseBuilder<T>>()

            definitions.forEach { definition ->
                when (val r = definition.create()) {
                    is KarangoIndexBuilder.EnsureResult.Ensured -> {
                        driver.log.info(
                            "[OK] Ensured index '${r.qualifiedName()}' (${r.idx.type}) on fields ${r.fields}"
                        )
                    }

                    is KarangoIndexBuilder.EnsureResult.Kept -> when (r.differences.isEmpty()) {
                        true -> driver.log.info(
                            "[OK] Kept index '${r.qualifiedName()}' (${r.idx.type}) on fields ${r.fields}"
                        )

                        false -> driver.log.warning(
                            "[WARNING] Kept index '${r.qualifiedName()}' although it differs from its definition " +
                                    "(${r.differences.joinToString("; ")}). validateIndexes() reports it, " +
                                    "recreateIndexes() rebuilds it."
                        )
                    }

                    is KarangoIndexBuilder.EnsureResult.ReCreated -> {
                        driver.log.info(
                            "[OK] Re-Created index '${r.qualifiedName()}' (${r.idx.type}) on fields ${r.fields}"
                        )
                    }

                    // No server text, codes only: a 1210 quotes the conflicting _key (ULTRA-00300)
                    is KarangoIndexBuilder.EnsureResult.Error -> {
                        val retry = r.retryable && attempt < maxAttempts
                        if (retry) {
                            again += definition
                        }

                        when {
                            // Neither the old nor the new index is there: an ERROR, also when tried again
                            r.restoreError != null -> driver.log.error(
                                "[ERROR] Creating index '${r.qualifiedName()}' on fields ${r.fields} failed, " +
                                        r.describe() + if (retry) " (will retry)" else "",
                            )

                            retry -> driver.log.warning(
                                "[WARNING] Will retry to create index '${r.qualifiedName()}' on fields ${r.fields}, " +
                                        r.describe(),
                            )

                            else -> driver.log.error(
                                "[ERROR] Creating index '${r.qualifiedName()}' on fields ${r.fields} failed, " +
                                        r.describe(),
                            )
                        }
                    }
                }
            }

            definitions = again

            // Wait before retrying (once per attempt, not per error)
            if (definitions.isNotEmpty()) {
                delay(1000.milliseconds)
            }
        }
    }

    override suspend fun recreateIndexes() = withContext(NonCancellable) {
        // Delete all indexes
        val coll = getArangoCollection()

        val indexes = coll.indexes.await()
            .filter { it.type != IndexType.primary }

        indexes.forEach {
            val name = "$name::${it.name}"
            try {
                val deleted: String = coll.deleteIndex(it.id).await()
                driver.log.info("[OK] Deleted index '$deleted'")
            } catch (e: ArangoDBException) {
                // Already gone (another instance recreating at the same time) is fine
                if (e.errorNum != KarangoIndexBuilder.ERROR_INDEX_NOT_FOUND) {
                    driver.log.error(
                        "[Error] Deleting index '$name' failed: ${e::class.simpleName}, " +
                                "ErrNum: ${e.errorNum} ResponseCode: ${e.responseCode}"
                    )
                }
            }
        }

        // Create the indexes. One the server refuses (a unique index over duplicate values, say) is then
        // missing: nothing is put back here, the failure is logged as an ERROR.
        ensureIndexes()
    }

    /**
     * Override this function to ensure indexes on the repo
     */
    protected open fun KarangoIndexBuilder<T>.buildIndexes() {}

    // //  Common Queries  ////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Get the number of entries in the collection
     */
    suspend fun count(): Long = queryFirst { RETURN(COUNT(repo)) }!!.toLong()

    /**
     * Inserts the given object into the database and returns the saved version
     */
    override suspend fun <X : T> insert(new: New<X>): Stored<X> {
        new.requireValidIds(name)

        // Apply before save hooks
        val beforeHookApplied = hooks.applyOnBeforeSaveHooks(this, new)

        // Save
        @Suppress("UNCHECKED_CAST")
        val storedInDb = findFirst {
            INSERT(beforeHookApplied) INTO repo
        }!! as Stored<X>

        // A write: newer than any read still running (ULTRA-00372)
        driver.codec.entityCache.put(storedInDb._id, storedInDb)

        // Apply after save hooks
        return fireOnAfterSaveHooks(storedInDb)
    }

    /**
     * Updates the given obj in the database and returns the saved version
     */
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> {
        stored.requireArangoIds(name)

        // Apply before save hooks
        val beforeHookApplied = hooks.applyOnBeforeSaveHooks(this, stored)

        // Save
        @Suppress("UNCHECKED_CAST")
        val storedInDb = findFirst {
            UPSERT_REPLACE(beforeHookApplied) INTO repo
        }!! as Stored<X>

        // A write: newer than any read still running (ULTRA-00372)
        driver.codec.entityCache.put(storedInDb._id, storedInDb)

        // Apply after save hooks
        return fireOnAfterSaveHooks(storedInDb)
    }

    /**
     * Removes the given entity and fires the OnAfterDelete hooks, only when something was deleted.
     *
     * Errors as for `remove(idOrKey)`: count 0 when the entity is already gone, else thrown. Its `_id` must be exactly
     * `"<name>/<_key>"`, else [IllegalArgumentException] (ULTRA-00111). A `_key` with a slash gives count 0: ArangoDB
     * cannot hold such a key, so the document is already gone, as Monko answers for a missing row.
     */
    override suspend fun <X : T> remove(entity: Stored<X>): RemoveResult {
        entity.requireValidIds(name)

        if (entity._key.contains('/')) {
            return RemoveResult(count = 0, query = null)
        }

        val result = remove(entity._id)

        if (result.count > 0) {
            fireOnAfterDeleteHooks(entity)
        }

        return result
    }

    /**
     * Removes multiple entities and fires no hooks.
     *
     * Runs with `ignoreErrors`, so a document that cannot be removed is skipped and not counted. Clears the request's
     * entity cache: which documents went is not known, and a later Ref must not find a removed one (ULTRA-00372).
     */
    suspend fun <X : T> remove(entities: Iterable<Stored<X>>): RemoveResult {
        return try {
            query {
                FOR(repo) {
                    FILTER(it._id IN entities.map { e -> e._id })

                    REMOVE(it).IN(repo) {
                        ignoreErrors = true
                    }
                }
            }.let {
                RemoveResult(count = it.count, query = it.query)
            }
        } finally {
            // Also when it failed: some documents may be gone
            driver.codec.entityCache.clear()
        }
    }

    /**
     * Removes the document with the given id or key.
     *
     * Returns count 0 when the document is already gone (1202). Any other error is thrown as [KarangoQueryException],
     * including a lock conflict (1200) with another transaction: the delete did not happen and may be retried.
     * An empty key (e.g. from `"collection/"`) matches nothing and gives count 0 without a query, as on Monko; a key
     * with illegal characters is not found (1202). So does an id of another collection; one with more than one slash
     * throws [IllegalArgumentException] (ULTRA-00111).
     */
    override suspend fun remove(idOrKey: String): RemoveResult {
        val key = idOrKey.keyInForRemove(name) ?: return RemoveResult(count = 0, query = null)

        if (key.isEmpty()) {
            return RemoveResult(count = 0, query = null)
        }

        val result = try {
            query {
                REMOVE(key) IN repo
            }.let {
                RemoveResult(count = it.count, query = it.query)
            }
        } catch (e: KarangoQueryException) {
            if (e.errorNum in nothingRemovedErrorNums) RemoveResult(count = 0, query = e.query) else throw e
        }

        // Gone: a Ref resolved later in this request fails "not found" (ULTRA-00372)
        driver.codec.entityCache.put("$name/$key", null)

        return result
    }

    /**
     * Removes all entries from the collection and clears the request's entity cache (ULTRA-00372).
     */
    override suspend fun removeAll(): RemoveResult = try {
        query {
            FOR(repo) { c ->
                REMOVE(c._key) IN repo
            }
        }.let {
            RemoveResult(count = it.count, query = it.query)
        }
    } finally {
        // Also when it failed: some documents may be gone
        driver.codec.entityCache.clear()
    }

    /**
     * Finds all return them as [Stored] entities
     */
    override suspend fun findAll(): Cursor<Stored<T>> = find {
        queryOptions {
            it.count(true).fullCount(true)
        }

        FOR(repo) {
            RETURN(it)
        }
    }

    suspend inline fun <reified C> findPartial(
        crossinline builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<out C>,
    ): KarangoCursor<Stored<C>> = query {
        builder().AS(kType<C>().wrapWith<Stored<C>>().list)
    }

    /**
     * Returns all results as [Stored] entities
     */
    suspend fun <X : T> find(
        builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<out X>,
    ): KarangoCursor<Stored<X>> =
        query {
            builder().wrapAsStored()
        }

    /**
     * Convenience function that returns [Stored] entities and converts to Cursor to a List right away.
     */
    suspend fun <X : T> findList(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<out X>): List<Stored<X>> =
        find(builder).toList()

    /**
     * Returns the first result as [Stored] entity
     */
    suspend fun <X : T> findFirst(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<out X>): Stored<X>? =
        queryFirst {
            builder().wrapAsStored()
        }

    /**
     * Find one by id or key and return it as [Stored] entity.
     *
     * An id of another collection, or with more than one slash, finds nothing (ULTRA-00111).
     */
    override suspend fun findById(id: String?): Stored<T>? {
        val key = id?.keyIn(name)

        return when {
            key.isNullOrBlank() -> null

            else -> queryFirst {
                RETURN(DOCUMENT(repo, key)).wrapAsStored()
            }
        }
    }

    /**
     * Find by multiple [ids] or keys and return them as [Stored] entities
     */
    suspend fun findByIds(vararg ids: String): Cursor<Stored<T>> = findByIds(ids.toList())

    /**
     * Find by multiple [ids] or keys and returns them as [Stored] entities.
     *
     * Ids of another collection, or with more than one slash, find nothing (ULTRA-00111).
     */
    suspend fun findByIds(ids: Collection<String>): KarangoCursor<Stored<T>> = query {
        FOR(DOCUMENT(repo, ids.mapNotNull { it.keyIn(name) })) { d ->
            RETURN(d)
        }.wrapAsStored()
    }

    /**
     * Find an entity by id and [modify] its data part
     */
    suspend fun modifyById(id: String, modify: suspend (T) -> T): Stored<T>? {

        return when (val loaded = findById(id)) {
            null -> null

            else -> save(loaded, modify)
        }
    }

    /**
     * Find an entity by id and [modify] its data part when the given [condition] is fulfilled
     */
    suspend fun modifyByIdWhen(id: String, condition: (Stored<T>) -> Boolean, modify: suspend (T) -> T): Stored<T>? {

        return when (val loaded = findById(id)) {
            null -> null

            else -> when (condition(loaded)) {
                true -> save(loaded, modify)

                else -> null
            }
        }
    }

    /**
     * Performs the query
     */
    suspend fun <X> query(query: AqlTypedQuery<X>): KarangoCursor<X> = driver.query(query)

    /**
     * Performs a query and returns a cursor of results
     */
    suspend fun <X> query(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<X>): KarangoCursor<X> =
        driver.query(builder)

    /**
     * Performs a query and return a list of results
     *
     * This means that the internal [Cursor] is completely iterated and converted into a [List]
     */
    suspend fun <X> queryList(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<X>): List<X> =
        query(builder).toList()

    /**
     * Performs a query and returns the first result or null
     */
    suspend fun <X> queryFirst(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<X>): X? =
        query(builder).firstOrNull()

    // //  BatchInsert  //////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Inserts multiple elements with a single query.
     *
     * see [BatchInsertRepository.batchInsert]
     */
    override suspend fun <X : T> batchInsert(values: List<New<X>>): List<Stored<X>> {
        values.forEach { it.requireValidIds(name) }

        val mapped: List<Storable<X>> = values.map {
            hooks.applyOnBeforeSaveHooks(this, it)
        }

        // NOTICE: We need to give the TypeRef explicitly at the moment
        //         Otherwise the inner Type-Variable T (List<Storable<T>>) is not resolved, resulting in an error.
        val type = getType().wrapWith<Storable<X>>().list

        val result: KarangoCursor<Stored<X>> = query {

            val vals = LET("values", mapped.aql(type))

            FOR(vals) { item ->
                INSERT(item) INTO repo
            }.wrapAsStored()
        }

        return result.map {
            // A write: newer than any read still running (ULTRA-00372)
            driver.codec.entityCache.put(it._id, it)

            fireOnAfterSaveHooks(it)
        }
    }

    /**
     * Hands the after-save hooks to the driver hook scope, which decides whether they are awaited
     * or launched, and returns [stored] unchanged.
     */
    private suspend fun <X : T> fireOnAfterSaveHooks(stored: Stored<X>): Stored<X> {
        driver.hookScope.runHook("$name.onAfterSave") {
            hooks.applyOnAfterSaveHooks(this, stored)
        }

        return stored
    }

    /**
     * Hands the after-delete hooks to the driver hook scope, which decides whether they are awaited
     * or launched, and returns [stored] unchanged.
     */
    private suspend fun <X : T> fireOnAfterDeleteHooks(stored: Stored<X>): Stored<X> {
        driver.hookScope.runHook("$name.onAfterDelete") {
            hooks.applyOnAfterDeleteHooks(this, stored)
        }

        return stored
    }

    // //  HELPERS  //////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Cast a terminal expr to a [Stored] entity.
     *
     * This is used to tell the deserialization, that we actually want [Stored] entities to be returned
     */
    private fun <U> AqlTerminalExpr<out U>.wrapAsStored(): AqlTerminalExpr<Stored<U>> =
        AS(repo.storedType.wrapWith<Stored<U>>().list)
}
