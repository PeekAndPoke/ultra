package io.peekandpoke.monko

import com.mongodb.MongoCommandException
import com.mongodb.MongoException
import com.mongodb.client.model.CreateCollectionOptions
import com.mongodb.client.model.Filters.eq
import io.peekandpoke.monko.MonkoIndexBuilder.TtlIndexBuilder
import io.peekandpoke.monko.lang.MongoExpression
import io.peekandpoke.monko.lang.MongoIterableExpr
import io.peekandpoke.monko.lang.MongoNameExpr
import io.peekandpoke.monko.lang.MongoPrinter
import io.peekandpoke.monko.lang.MongoPropertyPath
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultModels
import io.peekandpoke.ultra.vault.keyIn
import io.peekandpoke.ultra.vault.requireValidIds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import org.bson.Document
import java.util.Date

/** MongoDB: a collection of that name exists already. */
private const val NAMESPACE_EXISTS = 48

/** See [MonkoRepository.withTtlDate]. */
internal fun withTtlDate(document: Document, epochSecondsField: String?): Document {
    epochSecondsField ?: return document

    val seconds = epochSecondsField.split(".")
        .fold<String, Any?>(document) { value, step -> (value as? Map<*, *>)?.get(step) } as? Number

    when (seconds) {
        null -> document.remove(TtlIndexBuilder.DATE_FIELD)
        // Clamped, so that far-future seconds cannot overflow the millis
        else -> document[TtlIndexBuilder.DATE_FIELD] =
            Date(seconds.toLong().coerceIn(Long.MIN_VALUE / 1000, Long.MAX_VALUE / 1000) * 1000)
    }

    return document
}

abstract class MonkoRepository<T : Any>(
    override val name: String,
    override val storedType: TypeRef<T>,
    protected val driver: MonkoDriver,
    private val hooks: Hooks<T> = Hooks.empty(),
) : Repository<T>, MongoExpression<List<T>> {

    override val connection: String by lazy {
        driver.getConnectionName()
    }

    override val repo: MonkoRepository<T> get() = this

    override fun getHooks(): Hooks<T> = hooks

    val repoExpr: MongoIterableExpr<T> = MongoIterableExpr("repo", this)

    override fun print(p: MongoPrinter) {
        p.append(
            MongoNameExpr(name = name, type = TypeRef.String)
        )
    }

    /** Override this to define indexes using the DSL. */
    protected open fun MonkoIndexBuilder<T>.buildIndexes() {}

    /** The epoch-seconds field whose BSON Date copy every write adds, see [withTtlDate]. */
    private val ttlSourceField: String? by lazy { MonkoIndexBuilder(this).apply { buildIndexes() }.ttlSourceField() }

    /**
     * Adds to [document] (an entity as slumbered) the BSON Date copy of its epoch-seconds TTL field
     * ([MonkoIndexBuilder.TtlIndexBuilder.fromEpochSeconds]), or removes it while that field is null. Insert and save
     * call it; so must code that writes whole documents itself, and an update that sets the TTL field must set the
     * copy as well.
     */
    protected fun withTtlDate(document: Document): Document = withTtlDate(document, ttlSourceField)

    /** Extracts a dot-notation field path string from a KSP-generated property path. */
    fun <R> field(block: (MongoIterableExpr<T>) -> MongoPropertyPath<R, *>): String {
        return block(repoExpr).toFieldPath()
    }

    /**
     * Gives the chance to modify the options used for creating the collection, e.g. capped, time-series, clustered,
     * a validator or a collation. Used only when [ensureRepository] creates a missing collection: an existing one is
     * never changed, so a collection that needs other options than it has must be recreated by hand.
     */
    protected open fun modifyCollectionCreationOptions(options: CreateCollectionOptions): CreateCollectionOptions {
        return options
    }

    /**
     * Creates the collection only when it is missing (maintainer decision for ULTRA-00373), with the options of
     * [modifyCollectionCreationOptions]. The existence check needs only the read role, so a least-privilege user with
     * existing collections starts. A collection created by someone else in between (NamespaceExists, 48) is fine.
     * Talks to the server even for a repository without indexes, so an unreachable database fails the ensure.
     */
    override suspend fun ensureRepository() {
        val exists = driver.database.listCollectionNames()
            .filter(eq("name", name))
            .authorizedCollections(true)
            .firstOrNull() != null

        if (exists) return

        try {
            driver.database.createCollection(name, modifyCollectionCreationOptions(CreateCollectionOptions()))
        } catch (e: MongoCommandException) {
            if (e.errorCode != NAMESPACE_EXISTS) throw e
        }
    }

    override suspend fun validateIndexes(): VaultModels.IndexesInfo {
        val builder = MonkoIndexBuilder(this).apply { buildIndexes() }
        return builder.validate(driver, name)
    }

    override suspend fun ensureIndexes() {
        val builder = MonkoIndexBuilder(this).apply { buildIndexes() }
        val results = builder.create(driver, name)

        results.forEach { result ->
            when (result) {
                is MonkoIndexBuilder.EnsureResult.Ensured -> { /* created */
                }

                is MonkoIndexBuilder.EnsureResult.Kept -> if (result.differences.isNotEmpty()) {
                    driver.log.warning(
                        "Kept index ${result.name} on $name although it differs from its definition " +
                                "(${result.differences.joinToString("; ")}). validateIndexes() reports it, " +
                                "recreateIndexes() rebuilds it."
                    )
                }

                is MonkoIndexBuilder.EnsureResult.ReCreated -> { /* recreated with new fields */
                }

                // The code, not the text: an E11000 quotes a stored value (ULTRA-00300). describe() prints codes only.
                is MonkoIndexBuilder.EnsureResult.Error -> when (result.restoreError) {
                    // The old index is still there (or there was none)
                    null -> driver.log.warning("Failed to create index ${result.name} on $name: ${result.describe()}")
                    // Neither the old nor the new index is there
                    else -> driver.log.error("Failed to create index ${result.name} on $name: ${result.describe()}")
                }
            }
        }
    }

    override suspend fun getStats(): VaultModels.RepositoryStats {
        val coll = driver.database.getCollection<Document>(name)
        val stats = driver.database.runCommand(Document("collStats", name))

        val docCount = stats.getNumberOrNull("count")?.toLong()
        val docAvgSize = stats.getNumberOrNull("avgObjSize")?.toLong()
        val docTotalSize = run {
            if (docCount == null || docAvgSize == null) {
                null
            } else {
                docCount * docAvgSize
            }
        }

        return VaultModels.RepositoryStats(
            type = null,
            isSystem = null,
            status = null,
            storage = VaultModels.RepositoryStats.Storage(
                count = docCount,
                totalSize = docTotalSize,
                avgSize = docAvgSize,
            ),
            indexes = VaultModels.RepositoryStats.Indexes(
                count = stats.getNumberOrNull("nindexes")?.toLong(),
                totalSize = stats.getNumberOrNull("totalIndexSize")?.toLong(),
            ),
            custom = listOf(
                VaultModels.RepositoryStats.Custom.of(
                    name = "Read / Write",
                    entries = mapOf(
                        "Read Concern" to coll.readConcern.toString(),
                        "Read Preference" to coll.readPreference.name,
                        "Write Concern" to coll.writeConcern.toString(),
                    )
                )
            ),
        )
    }

    override suspend fun recreateIndexes() = withContext(NonCancellable) {
        try {
            driver.listIndexes(collection = name).forEach { index ->
                val indexName = index["name"].toString()
                // MongoDB forbids dropping the _id_ index
                if (indexName != "_id_") {
                    try {
                        driver.dropIndex(collection = name, indexName = indexName)
                    } catch (e: MongoException) {
                        // Already gone (another instance recreating at the same time) is fine; anything else is
                        // logged (the code, not the text) and the next index is dropped
                        if (e.code != MonkoIndexBuilder.INDEX_NOT_FOUND) {
                            driver.log.error(
                                "Failed to drop index $indexName on $name: ${e::class.simpleName}, code ${e.code}"
                            )
                        }
                    }
                }
            }
        } finally {
            // One the server refuses (a unique index over duplicate values, say) is then missing: nothing is put
            // back here, the failure is logged.
            ensureIndexes()
        }
    }

    override suspend fun findAll(): MonkoCursor<Stored<T>> {
        val result = driver.findStored(collection = name, type = storedType)

        return result
    }

    /** Find documents using the type-safe DSL. The [repoExpr] is passed as lambda parameter for property path access. */
    suspend fun find(query: MonkoDriver.FindQueryBuilder.(r: MongoIterableExpr<T>) -> Unit): MonkoCursor<Stored<T>> {
        return driver.findStored(collection = name, type = storedType) {
            query(repoExpr)
        }
    }

    /**
     * Finds by id or key; an id of another collection, or with more than one slash, finds nothing (ULTRA-00111). A key
     * of 24 hex characters finds its document stored as the String or the ObjectId, in either letter case
     * ([MonkoDriver.idForms], ULTRA-00376); of a duplicate, the ObjectId copy.
     */
    override suspend fun findById(id: String?): Stored<T>? {
        val key = id?.keyIn(name) ?: return null

        return driver.findStoredByKey(collection = name, type = storedType, key = key)
    }

    override suspend fun <X : T> insert(new: New<X>): Stored<X> {
        new.requireValidIds(name)

        // Apply before save hooks
        val beforeHookApplied = hooks.applyOnBeforeSaveHooks(this, new)

        val storedInDb = driver.insertOne(
            collection = name,
            value = beforeHookApplied.resolve(),
            key = new._key.takeIf { it.isNotBlank() },
            beforeWrite = { withTtlDate(it) },
        )

        // Apply after save hooks
        return fireOnAfterSaveHooks(storedInDb)
    }

    /**
     * Inserts [values] with one round trip ([MonkoDriver.insertMany]), as [insert] does each: ids checked first,
     * before-save hooks, the TTL date copy, after-save hooks. For a `BatchInsertRepository.batchInsert`.
     *
     * Ordered: a write error stops the batch; the entities before it stay written, are cached and get their
     * after-save hooks, then the error is thrown. The rest are neither written nor hooked. On any other failure (a
     * timeout, a lost connection) what was written is unknown, and no hooks run. A write concern error alone still
     * throws, after the whole batch was written, cached and hooked.
     */
    protected suspend fun <X : T> insertMany(values: List<New<X>>): List<Stored<X>> {
        values.forEach { it.requireValidIds(name) }

        val beforeHookApplied = values.map { hooks.applyOnBeforeSaveHooks(this, it) }

        val storedInDb = driver.insertMany(
            collection = name,
            values = values.zip(beforeHookApplied) { new, applied ->
                new._key.takeIf { it.isNotBlank() } to applied.resolve()
            },
            beforeWrite = { withTtlDate(it) },
            // Ordered: what was written before a failure gets its after-save hooks too, then the error is thrown
            onPartialWrite = { written -> written.forEach { fireOnAfterSaveHooks(it) } },
        )

        return storedInDb.map { fireOnAfterSaveHooks(it) }
    }

    /**
     * Saves [stored], whose `_id` must be exactly `"<name>/<_key>"` (else [IllegalArgumentException]).
     *
     * The document is replaced in whichever form its `_id` is stored ([MonkoDriver.idForms]); a key found in no form is
     * inserted as [MonkoDriver.storedId], a 24-hex key as its ObjectId (ULTRA-00376).
     *
     * A `_key` with a slash is a legacy document, written before keys were checked (ULTRA-00111): it is updated in
     * place and never created, so a missing one throws [IllegalArgumentException].
     */
    @Suppress("UNCHECKED_CAST")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> {
        stored.requireValidIds(name)
        // An empty key would upsert the document with _id ""
        require(stored._key.isNotEmpty()) { "A stored entity has a key" }

        val beforeHookApplied = hooks.applyOnBeforeSaveHooks(this, stored) as Stored<X>

        if (beforeHookApplied._key.contains('/')) {
            val replaced = driver.replaceExisting(name, beforeHookApplied, beforeWrite = { withTtlDate(it) })
            require(replaced) { "A document key has no slash" }
        } else {
            driver.replaceOne(collection = name, stored = beforeHookApplied, beforeWrite = { withTtlDate(it) })
        }

        return fireOnAfterSaveHooks(beforeHookApplied)
    }

    override suspend fun remove(idOrKey: String): RemoveResult {
        return driver.deleteOne(collection = name, idOrKey = idOrKey)
    }

    /**
     * Removes the given entity and fires the OnAfterDelete hooks, only when something was deleted.
     *
     * Its `_id` must be exactly `"<name>/<_key>"` (else [IllegalArgumentException]); the `_key` is then used verbatim,
     * so a legacy document with a slash in it can be removed (ULTRA-00111).
     */
    override suspend fun <X : T> remove(entity: Stored<X>): RemoveResult {
        val key = entity.requireValidIds(name)._key
        val result = driver.deleteMany(collection = name, filter = MonkoDriver.idFilter(key))

        driver.forget(collection = name, key = key)

        if (result.count > 0) {
            fireOnAfterDeleteHooks(entity)
        }

        return result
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

    suspend fun modifyById(id: String, block: (T) -> T): Stored<T>? {
        val existing = findById(id) ?: return null
        val modified = existing.modify(block)
        return save(modified)
    }

    /** Inserts [value] under [key], which may be an id, as `insert(key, new)` does. */
    @JvmName("insertWithKey")
    suspend fun insert(key: String, value: T): Stored<T> {
        return insert(key = key, new = value)
    }

    override suspend fun removeAll(): RemoveResult {
        return driver.removeAll(collection = name)
    }

    /**
     * [id] with its key as [MonkoDriver.canonicalKey] spells it (ULTRA-00376): a 24-hex key all in lower or all in
     * upper case in lower case, any other key as it is; null (no shared entry) for a mixed-case 24-hex key.
     */
    override fun canonicalId(id: String): String? {
        val slash = id.indexOf('/')
        val key = MonkoDriver.canonicalKey(id.substring(slash + 1)) ?: return null

        return id.substring(0, slash + 1) + key
    }

    /** See [MonkoDriver.findIdFormDuplicates]. */
    suspend fun findIdFormDuplicates(): List<String> = driver.findIdFormDuplicates(collection = name)
}
