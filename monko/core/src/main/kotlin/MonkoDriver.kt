package io.peekandpoke.monko

import com.mongodb.ErrorCategory
import com.mongodb.ExplainVerbosity
import com.mongodb.MongoBulkWriteException
import com.mongodb.MongoException
import com.mongodb.client.model.Accumulators
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.DropIndexOptions
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndReplaceOptions
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Projections
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.Sorts
import com.mongodb.client.result.InsertOneResult
import com.mongodb.kotlin.client.coroutine.FindFlow
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoDatabase
import io.peekandpoke.monko.vault.vault.MongoTypedQuery
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.keyInForRemove
import io.peekandpoke.ultra.vault.profiling.NullQueryProfiler
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import io.peekandpoke.ultra.vault.profiling.withholdingValues
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.bson.BSONException
import org.bson.BsonArray
import org.bson.BsonDocument
import org.bson.BsonDocumentReader
import org.bson.BsonInt32
import org.bson.BsonNull
import org.bson.BsonString
import org.bson.BsonType
import org.bson.BsonValue
import org.bson.Document
import org.bson.codecs.DecoderContext
import org.bson.codecs.DocumentCodec
import org.bson.conversions.Bson
import org.bson.json.JsonWriterSettings
import org.bson.types.ObjectId
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

class MonkoDriver(
    private val lazyCodec: Lazy<MonkoCodec>,
    private val lazyClient: Lazy<MongoClient>,
    private val lazyDatabase: Lazy<MongoDatabase>,
    private val lazyProfiler: Lazy<QueryProfiler> = lazy { NullQueryProfiler },
    val log: Log = NullLog,
    val hookScope: VaultHookScope = VaultHookScope.Inline(),
) {
    companion object {
        /**
         * The server version per client, asked once per JVM: the driver is created per request, and copied per
         * repository (`withLog`, `withholdingQueryValues`), so a per-instance lazy asked the server again each time.
         */
        private val versions: MutableMap<MongoClient, String> = Collections.synchronizedMap(WeakHashMap())

        private fun versionOf(client: MongoClient): String = versions.getOrPut(client) {
            runBlocking {
                client
                    .getDatabase("admin")
                    .runCommand(Document("buildInfo", 1))
                    .getString("version")
            }
        }

        private val prettyJsonWriterSettings = JsonWriterSettings.builder().indent(true).build()

        private fun Document.toPrettyJson(): String {
            return toBsonDocument().toJson(prettyJsonWriterSettings)
        }

        /**
         * The spelling of [key] the entity cache keys its document by (ULTRA-00376): a key of 24 hex characters, all in
         * lower or all in upper case, in lower case, as the hex of its ObjectId reads; any other key as it is. Null for
         * a mixed-case 24-hex key, which has no cache entry: it may name a legacy String `_id` that the lower-case key
         * does not reach.
         */
        internal fun canonicalKey(key: String): String? = when {
            !ObjectId.isValid(key) -> key
            key == key.lowercase() || key == key.uppercase() -> key.lowercase()
            else -> null
        }

        /** True for a legacy `_id`: a String that is 24 hex characters, written before ULTRA-00376. */
        internal fun isLegacyHexString(id: Any?): Boolean = id is String && ObjectId.isValid(id)

        /**
         * The `_id` a document of [key] is written with (ULTRA-00376): a key of 24 hex characters, in either case, as
         * its ObjectId; any other key as the String.
         */
        internal fun storedId(key: String): Any = if (ObjectId.isValid(key)) ObjectId(key) else key

        /**
         * The values the `_id` of the document of [key] may have (ULTRA-00376). A key of 24 hex characters: the String
         * as given, in lower and in upper case, and the ObjectId (Mongo generates one for an insert without a key, and
         * [Stored._key] holds its hex). Any other key: the String.
         */
        internal fun idForms(key: String): List<Any> = when (ObjectId.isValid(key)) {
            true -> listOf(key, key.lowercase(), key.uppercase()).distinct() + ObjectId(key)
            false -> listOf(key)
        }

        /** Matches the document of [key] whatever form of [idForms] its `_id` has: how Monko finds by key. */
        fun idFilter(key: String): Bson {
            val forms = idForms(key)

            // Plain equality where there is one form: the query reads as before
            return forms.singleOrNull()?.let { Filters.eq("_id", it) } ?: Filters.`in`("_id", forms)
        }

        /**
         * The order that puts the ObjectId copy of a key before its legacy String copies (BSON orders String before
         * ObjectId), and of String copies the lower-case one first: a lookup or a save reaches that copy of a duplicate
         * (ULTRA-00376). The `_id` index serves it.
         */
        val idSort: Bson = Sorts.descending("_id")

        /** The ObjectId a 24-hex [key] is written as (either case), null for any other key (ULTRA-00376). */
        fun objectIdOrNull(key: String): ObjectId? = if (ObjectId.isValid(key)) ObjectId(key) else null

        /**
         * How many 24-hex keys one legacy String lookup of a batch insert covers: up to three Strings each, so a lookup
         * stays far below MongoDB's 16 MB command size limit (ULTRA-00376).
         */
        internal const val LEGACY_CHECK_CHUNK_KEYS: Int = 10_000

        /** The server's code for a duplicate key (E11000). */
        internal const val DUPLICATE_KEY: Int = 11000

        /** The `_key` of a document whose `_id` is [id]: an ObjectId as its lower-case hex, anything else as stored. */
        fun keyOf(id: Any?): String = when (id) {
            is ObjectId -> id.toHexString()
            else -> "" + id
        }

        /** Matches every document except those of [keys], in every form of [idForms]. */
        fun idNotIn(keys: Collection<String>): Bson = Filters.nin("_id", keys.flatMap(::idForms))

        private val documentCodec = DocumentCodec()

        /** The logical operators whose operand is a list of query documents. */
        private val LOGICAL_OPERATORS = setOf("\$and", "\$or", "\$nor")

        /**
         * The query operators that may stand at a value position (ULTRA-00228). A closed set, not "starts with `$`": a
         * map keyed by a bcrypt or argon2 hash (`$2b$10$…`, `$argon2id$…`) also starts with `$`, and walking it would
         * print the hash as a key. A document with any other key is bound whole.
         */
        private val VALUE_OPERATORS = setOf(
            "eq", "ne", "gt", "gte", "lt", "lte", "in", "nin",
            "exists", "type", "regex", "options", "not", "elemMatch", "size", "all", "mod",
            "bitsAllSet", "bitsAnySet", "bitsAllClear", "bitsAnyClear",
            "geoWithin", "geoIntersects", "near", "nearSphere", "geometry", "maxDistance", "minDistance",
            "box", "center", "centerSphere", "polygon",
            // the options of `$text`, so its operand stays readable
            "search", "language", "caseSensitive", "diacriticSensitive",
        ).map { "\$$it" }.toSet()

        /** The operators that may stand at a QUERY position, beside field names: the logical ones and the top-level ones. */
        private val QUERY_OPERATORS = LOGICAL_OPERATORS + setOf("expr", "where", "text", "comment", "jsonSchema").map { "\$$it" }

        /**
         * Placeholder-ises a query document, recording each value in [vars]. Its keys are field names and
         * operators, so they are kept; each value goes through [placeholderiseValue]. A document with a `$` key that is
         * none of [QUERY_OPERATORS] is no query, but data (a hash-keyed map passed as a filter): ONE value, like at a
         * value position (ULTRA-00228).
         */
        private fun placeholderiseQuery(query: BsonDocument, vars: MutableMap<String, Any?>): BsonValue {
            if (query.keys.any { it.startsWith("$") && it !in QUERY_OPERATORS }) return bind(query, vars)

            return BsonDocument().also { out ->
                query.forEach { (key, child) ->
                    out[key] = when {
                        key in LOGICAL_OPERATORS && child.isArray -> BsonArray(
                            child.asArray().map { if (it.isDocument) placeholderiseQuery(it.asDocument(), vars) else bind(it, vars) }
                        )

                        else -> placeholderiseValue(child, vars)
                    }
                }
            }
        }

        /**
         * Placeholder-ises what a field or an operator is compared with.
         *
         * Fail-closed: only an operator document (every key one of [VALUE_OPERATORS]) is walked, and an `$elemMatch`
         * operand is walked as a query. Anything else is ONE value -- a whole `$in` list, and an embedded
         * document, whose keys may be data (`{profile: {<secret>: 1}}`).
         */
        private fun placeholderiseValue(value: BsonValue, vars: MutableMap<String, Any?>): BsonValue {
            if (!value.isOperatorDocument()) return bind(value, vars)

            return BsonDocument().also { out ->
                value.asDocument().forEach { (operator, operand) ->
                    out[operator] = when {
                        // An `$elemMatch` operand is operators (`{$gte: 80}`) or a query (`{field: …}`)
                        operator == "\$elemMatch" && operand.isOperatorDocument() -> placeholderiseValue(operand, vars)
                        operator == "\$elemMatch" && operand.isDocument -> placeholderiseQuery(operand.asDocument(), vars)
                        else -> placeholderiseValue(operand, vars)
                    }
                }
            }
        }

        private fun BsonValue.isOperatorDocument(): Boolean =
            isDocument && asDocument().isNotEmpty() && asDocument().keys.all { it in VALUE_OPERATORS }

        /** Records [value] in [vars] and returns its `@pN:<type>` placeholder. */
        private fun bind(value: BsonValue, vars: MutableMap<String, Any?>): BsonString {
            val name = "p${vars.size + 1}"
            vars[name] = value.toPlain()
            return BsonString("@$name:${typeLabel(value)}")
        }

        /**
         * Mongo's `$type` alias of [value]'s BSON type, and an array's length: what the value IS, never the value.
         *
         * Read from the type alone, so nothing of the value can travel in it. It is what tells an `ObjectId`
         * `_id` from a string one -- the classic wrong-query bug -- which an untyped `@p1` hides.
         */
        private fun typeLabel(value: BsonValue): String = when (value.bsonType) {
            BsonType.ARRAY -> "array[${value.asArray().size}]"
            BsonType.DOUBLE -> "double"
            BsonType.STRING -> "string"
            BsonType.DOCUMENT -> "object"
            BsonType.BINARY -> "binData"
            BsonType.UNDEFINED -> "undefined"
            BsonType.OBJECT_ID -> "objectId"
            BsonType.BOOLEAN -> "bool"
            BsonType.DATE_TIME -> "date"
            BsonType.NULL -> "null"
            BsonType.REGULAR_EXPRESSION -> "regex"
            BsonType.DB_POINTER -> "dbPointer"
            BsonType.JAVASCRIPT -> "javascript"
            BsonType.SYMBOL -> "symbol"
            BsonType.JAVASCRIPT_WITH_SCOPE -> "javascriptWithScope"
            BsonType.INT32 -> "int"
            BsonType.TIMESTAMP -> "timestamp"
            BsonType.INT64 -> "long"
            BsonType.DECIMAL128 -> "decimal"
            BsonType.MIN_KEY -> "minKey"
            BsonType.MAX_KEY -> "maxKey"
            BsonType.END_OF_DOCUMENT, null -> "unknown"
        }

        /** The plain Java value a [Document] would hold, e.g. a `String` rather than a `BsonString`. */
        private fun BsonValue.toPlain(): Any? =
            documentCodec.decode(BsonDocumentReader(BsonDocument("v", this)), DecoderContext.builder().build())["v"]
    }

    class FindQueryBuilder internal constructor() {
        private val filters = mutableListOf<Bson>()

        /** All [filter] calls as one: null without any, the filter itself for one, a flat `$and` for several. */
        internal val filter: Bson?
            get() = when (filters.size) {
                0 -> null
                1 -> filters.single()
                else -> Filters.and(filters.toList())
            }

        private var sort: Bson? = null
        private var limit: Int? = null
        private var skip: Int? = null

        /** Adds a condition; repeated calls combine with AND. */
        fun filter(filter: Bson) {
            filters.add(filter)
        }

        fun sort(sort: Bson) {
            this.sort = sort
        }

        fun limit(limit: Int) {
            this.limit = limit
        }

        fun skip(skip: Int) {
            this.skip = skip
        }

        fun page(page: Int = 1, epp: Int = 20) {
            skip(maxOf(0, page - 1) * epp)
            limit(epp)
        }

        fun <T : Any> applyTo(flow: FindFlow<T>): FindFlow<T> {
            return flow
                .apply { filter?.let { filter(it) } ?: this }
                .apply { sort?.let { flow.sort(it) } ?: this }
                .apply { limit?.let { flow.limit(it) } ?: this }
                .apply { skip?.let { flow.skip(it) } ?: this }
        }

        /** The query with every value inline. A debugging aid: never record it, see [printQuery]. */
        fun print(): String {
            val doc = Document()
            doc["filter"] = filter?.toBsonDocument()
            doc["sort"] = sort?.toBsonDocument()
            doc["limit"] = limit
            doc["skip"] = skip

            return doc.toPrettyJson()
        }

        /**
         * The query as the profiler records it: every filter VALUE is an `@pN:<type>` placeholder, held in
         * [Printed.vars].
         *
         * The [collection], field names, `sort`, `limit` and `skip` stay in the text, as AQL keeps its collection,
         * attribute names and `LIMIT`. A sort value is a direction or a `{$meta: …}` expression, never a bind value.
         */
        internal fun printQuery(collection: String): Printed {
            val vars = linkedMapOf<String, Any?>()

            val doc = BsonDocument()
            doc["collection"] = BsonString(collection)
            doc["filter"] = filter?.let { placeholderiseQuery(it.toBsonDocument(), vars) } ?: BsonNull.VALUE
            doc["sort"] = sort?.toBsonDocument() ?: BsonNull.VALUE
            doc["limit"] = limit?.let { BsonInt32(it) } ?: BsonNull.VALUE
            doc["skip"] = skip?.let { BsonInt32(it) } ?: BsonNull.VALUE

            return Printed(query = doc.toJson(prettyJsonWriterSettings), vars = vars)
        }

        /** A placeholder-ised query and the values its placeholders stand for. */
        internal data class Printed(val query: String, val vars: Map<String, Any?>) {
            companion object {
                /**
                 * The query language this text is recorded under -- and ONLY text from [printQuery] may be.
                 *
                 * `VaultCollector` keeps a query's text by this label alone, so a path recording raw `print()`
                 * under it would put bind values into insights records. Before 2026-10-19 Monko recorded raw
                 * text as `json`; that label is no longer trusted.
                 */
                const val LANGUAGE: String = "mongo-bound"
            }
        }
    }

    val codec by lazyCodec
    val client by lazyClient
    val database by lazyDatabase
    val profiler by lazyProfiler

    fun withLog(newLog: Log) = MonkoDriver(
        lazyCodec = lazyCodec,
        lazyClient = lazyClient,
        lazyDatabase = lazyDatabase,
        lazyProfiler = lazyProfiler,
        log = newLog,
        hookScope = hookScope,
    )

    fun withProfiler(newProfiler: QueryProfiler) = MonkoDriver(
        lazyCodec = lazyCodec,
        lazyClient = lazyClient,
        lazyDatabase = lazyDatabase,
        lazyProfiler = lazy { newProfiler },
        log = log,
        hookScope = hookScope,
    )

    /**
     * This driver, but the profiler records no values of its queries: for a repository that holds credentials.
     * See `ValuesWithheldQueryProfiler`.
     */
    fun withholdingQueryValues() = MonkoDriver(
        lazyCodec = lazyCodec,
        lazyClient = lazyClient,
        lazyDatabase = lazyDatabase,
        lazyProfiler = lazy { lazyProfiler.value.withholdingValues() },
        log = log,
        hookScope = hookScope,
    )

    private val version: String by lazy { versionOf(client) }

    /** How many 24-hex keys one legacy String lookup of an insert covers ([LEGACY_CHECK_CHUNK_KEYS]); set by tests. */
    internal var legacyCheckChunkKeys: Int = LEGACY_CHECK_CHUNK_KEYS

    /**
     * Runs [block], throwing a driver error ([MongoException], or a [BSONException] from encoding) as a
     * [MonkoQueryException]: its text quotes values (ULTRA-00300). Every write and find of this driver goes through
     * it; so must code that uses [database] directly.
     *
     * [fieldNameChecks] also turns an [IllegalArgumentException] into one: the driver throws it for a field name it
     * refuses in a replacement document, quoting the name. Set it only when [block] is the driver call alone, so that
     * no argument check of ours is swallowed.
     */
    inline fun <R> sanitisingErrors(
        collection: String,
        operation: String,
        fieldNameChecks: Boolean = false,
        block: () -> R,
    ): R = try {
        block()
    } catch (e: MongoException) {
        throw MonkoQueryException.of(collection = collection, operation = operation, error = e)
    } catch (e: BSONException) {
        throw MonkoQueryException.of(collection = collection, operation = operation, error = e)
    } catch (e: IllegalArgumentException) {
        if (!fieldNameChecks) throw e
        throw MonkoQueryException.of(collection = collection, operation = operation, error = e)
    }

    fun getDatabaseVersion(): String {
        return version
    }

    fun getConnectionName(): String {
        val version = getDatabaseVersion()

        return "MongoDB($version)::${database.name}"
    }

    suspend fun listIndexes(collection: String): List<Document> {
        val coll = database.getCollection<Document>(collection)

        val result = coll.listIndexes()

        return result.toList()
    }

    suspend fun dropIndex(collection: String, indexName: String, options: DropIndexOptions = DropIndexOptions()) {
        val coll = database.getCollection<Document>(collection)

        coll.dropIndex(indexName = indexName, options = options)
    }

    /** Drops the index with the key pattern [keys]; the server answers 27 (IndexNotFound) when there is none. */
    suspend fun dropIndex(collection: String, keys: Document, options: DropIndexOptions = DropIndexOptions()) {
        val coll = database.getCollection<Document>(collection)

        coll.dropIndex(keys = keys, options = options)
    }

    suspend fun createIndex(collection: String, keys: Document, options: IndexOptions = IndexOptions()): String {
        val coll = database.getCollection<Document>(collection)

        val result = coll.createIndex(keys, options)

        return result
    }

    suspend fun insertOne(collection: String, document: Document): InsertOneResult {
        val coll = database.getCollection<Document>(collection)

        return sanitisingErrors(collection, "insertOne") { coll.insertOne(document) }
    }

    /**
     * Inserts [value] under [key], written as [storedId] (a 24-hex key as its ObjectId), or under a new ObjectId when
     * [key] is null. [beforeWrite] may add to the document.
     *
     * A 24-hex key that exists already fails as a duplicate ([MonkoQueryException], code 11000): as the ObjectId by
     * the unique `_id`, as a legacy String by a lookup first (ULTRA-00376).
     */
    suspend fun <T : Any> insertOne(
        collection: String,
        value: T,
        key: String?,
        beforeWrite: (Document) -> Unit = {},
    ): Stored<T> {
        @Suppress("UNCHECKED_CAST")
        val slumbered = codec.slumber(value) as Map<String, Any?>

        val document = Document(slumbered)
        key?.let { document["_id"] = storedId(it) }
        beforeWrite(document)

        key?.let { requireNoLegacyStringIds(collection, listOf(it), operation = "insertOne") }

        val result: InsertOneResult = insertOne(collection, document)

        val insertedId = result.insertedId ?: throw IllegalStateException("Insert failed")
        val stringId: String = when {
            insertedId.isString -> insertedId.asString().value
            insertedId.isObjectId -> insertedId.asObjectId().value.toHexString()
            else -> insertedId.toString()
        }

        return remember(
            collection = collection,
            stored = Stored(
                _id = "$collection/$stringId",
                _key = stringId,
                _rev = "",
                value = value,
            ),
        )
    }

    /**
     * Inserts [values], each under its key (null: a new ObjectId), with one round trip, and returns them in the same
     * order. [beforeWrite] may add to each document. An empty list sends nothing.
     *
     * A key is written as [storedId] (a 24-hex key as its ObjectId). One that exists already fails as a duplicate
     * ([MonkoQueryException], code 11000): as a legacy String, by one lookup for every 24-hex key of the batch before
     * anything is sent; as the ObjectId, by the server at that document (ULTRA-00376).
     *
     * Ordered: a write error stops the batch, and the documents before it stay written. Those are put into the entity
     * cache and handed to [onPartialWrite] before the error is thrown. On any other failure (a timeout, a lost
     * connection) what was written is unknown, and nothing is cached or handed on. A write concern error alone hands
     * on the whole batch before it is thrown.
     */
    suspend fun <T : Any> insertMany(
        collection: String,
        values: List<Pair<String?, T>>,
        beforeWrite: (Document) -> Unit = {},
        onPartialWrite: suspend (written: List<Stored<T>>) -> Unit = {},
    ): List<Stored<T>> {
        if (values.isEmpty()) return emptyList()

        val documents = values.map { (key, value) ->
            @Suppress("UNCHECKED_CAST")
            val slumbered = codec.slumber(value) as Map<String, Any?>

            Document(slumbered).also { document ->
                key?.let { document["_id"] = storedId(it) }
                beforeWrite(document)
            }
        }

        requireNoLegacyStringIds(collection, values.mapNotNull { it.first }, operation = "insertMany")

        /** The written [value] under [insertedId], remembered in the entity cache. */
        fun written(insertedId: BsonValue, value: T): Stored<T> {
            val stringId: String = when {
                insertedId.isString -> insertedId.asString().value
                insertedId.isObjectId -> insertedId.asObjectId().value.toHexString()
                else -> insertedId.toString()
            }

            return remember(
                collection = collection,
                stored = Stored(
                    _id = "$collection/$stringId",
                    _key = stringId,
                    _rev = "",
                    value = value,
                ),
            )
        }

        val coll = database.getCollection<Document>(collection)

        val result = sanitisingErrors(collection, "insertMany") {
            try {
                coll.insertMany(documents)
            } catch (e: MongoBulkWriteException) {
                // Ordered: every document before the first failed one is written
                val failedAt = e.writeErrors.minOfOrNull { it.index } ?: values.size
                val insertedIds = e.writeResult.inserts.associate { it.index to it.id }

                val prefix = (0 until failedAt).mapNotNull { idx ->
                    insertedIds[idx]?.let { written(it, values[idx].second) }
                }

                onPartialWrite(prefix)

                throw e
            }
        }

        return values.mapIndexed { idx, (_, value) ->
            written(result.insertedIds[idx] ?: throw IllegalStateException("Insert failed"), value)
        }
    }

    /** Replaces (upserts) the document of [stored]; [beforeWrite] may add to the document. */
    suspend fun <T : Any> replaceOne(
        collection: String,
        stored: Stored<T>,
        beforeWrite: (Document) -> Unit = {},
    ): Stored<T> {
        val written = replace(collection = collection, stored = stored, upsert = true, beforeWrite = beforeWrite)

        return remember(collection = collection, stored = stored, writtenId = written)
    }

    /**
     * Replaces the document with the `_key` of [stored] only if it exists; true when it did. Never inserts.
     * [beforeWrite] may add to the document.
     */
    suspend fun <T : Any> replaceExisting(
        collection: String,
        stored: Stored<T>,
        beforeWrite: (Document) -> Unit = {},
    ): Boolean {
        val written = replace(collection = collection, stored = stored, upsert = false, beforeWrite = beforeWrite)
            ?: return false

        remember(collection = collection, stored = stored, writtenId = written)

        return true
    }

    /**
     * Fails as a duplicate key, like the server's E11000, when any 24-hex key of [keys] is stored as a legacy String
     * `_id` in a form of [idForms]: the ObjectId the insert writes would be its twin (ULTRA-00376). One indexed lookup
     * per [legacyCheckChunkKeys] keys, so a large batch stays below the command size limit; it stops at the first hit.
     * None when no key is 24 hex characters.
     */
    private suspend fun requireNoLegacyStringIds(collection: String, keys: List<String>, operation: String) {
        val hexKeys = keys.filter { ObjectId.isValid(it) }

        if (hexKeys.isEmpty()) return

        val coll = database.getCollection<Document>(collection)

        val found = hexKeys.chunked(legacyCheckChunkKeys).any { chunk ->
            val strings = chunk.flatMap { key -> idForms(key).filterIsInstance<String>() }

            sanitisingErrors(collection, operation) {
                coll.countDocuments(Filters.`in`("_id", strings), CountOptions().limit(1))
            } > 0
        }

        if (found) {
            throw MonkoQueryException(
                collection = collection,
                operation = operation,
                code = DUPLICATE_KEY,
                message = "MongoDB failed $operation on '$collection' " +
                        "(legacy String _id, code $DUPLICATE_KEY, ${ErrorCategory.fromErrorCode(DUPLICATE_KEY)})",
            )
        }
    }

    /**
     * Replaces the document of the `_key` of [stored] in whichever form of [idForms] its `_id` has, keeping that `_id`;
     * of a duplicate, the ObjectId copy ([idSort]). With [upsert], a key found in no form is inserted as [storedId], as
     * [insertOne] writes it (ULTRA-00376). Returns the `_id` written, null when nothing was.
     */
    private suspend fun <T : Any> replace(
        collection: String,
        stored: Stored<T>,
        upsert: Boolean,
        beforeWrite: (Document) -> Unit,
    ): Any? {
        @Suppress("UNCHECKED_CAST")
        val slumbered = codec.slumber(stored.resolve()) as Map<String, Any?>

        // Without an _id: the replaced document keeps its own, a String or an ObjectId
        val document = Document(slumbered).apply { remove("_id") }
        beforeWrite(document)

        val coll = database.getCollection<Document>(collection)
        val id = storedId(stored._key)

        if (idForms(stored._key).size == 1) {
            // One form: one statement, as before
            val whole = Document("_id", id).apply { putAll(document) }
            val replaced = sanitisingErrors(collection, "replaceOne", fieldNameChecks = true) {
                coll.replaceOne(Filters.eq("_id", id), whole, ReplaceOptions().upsert(upsert))
            }

            return id.takeIf { replaced.matchedCount > 0 || replaced.upsertedId != null }
        }

        // The ObjectId copy wins a duplicate, so it goes first: plain _id equality, as before ULTRA-00376, which a
        // sharded collection serves on every server version
        val asObjectId = sanitisingErrors(collection, "replaceOne", fieldNameChecks = true) {
            coll.replaceOne(Filters.eq("_id", id), document, ReplaceOptions().upsert(false))
        }

        if (asObjectId.matchedCount > 0) return id

        // Not stored as an ObjectId (a legacy String document, or a key that does not exist yet): findAndModify with
        // `_id $in`, which needs MongoDB 7.1 or later on a sharded collection. Over every form, sorted ([idSort]): an
        // ObjectId copy written since the step above (an old instance in a rolling deploy) still wins, then the
        // lower-case String.
        val options = FindOneAndReplaceOptions().sort(idSort).projection(Projections.include("_id"))
        val matched = sanitisingErrors(collection, "replaceOne", fieldNameChecks = true) {
            coll.findOneAndReplace(idFilter(stored._key), document, options)
        }

        if (matched != null || !upsert) return matched?.get("_id")

        // In no form: inserted. The upsert matches this one form only, so two racing saves cannot write two documents.
        val inserted = Document("_id", id).apply { putAll(document) }

        sanitisingErrors(collection, "replaceOne", fieldNameChecks = true) {
            coll.replaceOne(Filters.eq("_id", id), inserted, ReplaceOptions().upsert(true))
        }

        return id
    }

    /**
     * Deletes the document with the given id or key, in every form of [idForms]: a duplicate stored both as the String
     * and the ObjectId goes as well, and counts (ULTRA-00376).
     *
     * An id of another collection deletes nothing (count 0); one with more than one slash throws
     * [IllegalArgumentException] (ULTRA-00111).
     */
    suspend fun deleteOne(collection: String, idOrKey: String): RemoveResult {
        val key = idOrKey.keyInForRemove(collection) ?: return RemoveResult(count = 0, query = null)

        val coll = database.getCollection<Document>(collection)
        val result = sanitisingErrors(collection, "deleteOne") {
            coll.deleteMany(idFilter(key))
        }

        forget(collection = collection, key = key)

        return RemoveResult(
            count = result.deletedCount,
            query = null,
        )
    }

    suspend fun deleteMany(collection: String, filter: Bson): RemoveResult {
        val coll = database.getCollection<Document>(collection)
        val result = sanitisingErrors(collection, "deleteMany") { coll.deleteMany(filter) }

        return RemoveResult(
            count = result.deletedCount,
            query = null,
        )
    }

    suspend fun updateMany(collection: String, filter: Bson, update: Bson): Long {
        val coll = database.getCollection<Document>(collection)
        val result = sanitisingErrors(collection, "updateMany") { coll.updateMany(filter, update) }

        return result.modifiedCount
    }

    suspend fun <T> findStored(
        collection: String,
        type: TypeRef<T>,
        query: FindQueryBuilder.() -> Unit = {},
    ): MonkoCursor<Stored<T>> = findStored(collection, type, cacheLegacyHexStrings = false, query = query)

    /**
     * The document of [key] in [collection], the copy every lookup reads: of a key stored in several forms the first
     * by [idSort]. Cached even when its `_id` is a legacy hex String, as no other copy can win the entry, unless its
     * key is mixed-case ([canonicalKey]) (ULTRA-00376).
     */
    internal suspend fun <T> findStoredByKey(collection: String, type: TypeRef<T>, key: String): Stored<T>? =
        findStored(collection, type, cacheLegacyHexStrings = true) {
            filter(idFilter(key))
            if (idForms(key).size > 1) sort(idSort)
            limit(1)
        }.asFlow().firstOrNull()

    private suspend fun <T> findStored(
        collection: String,
        type: TypeRef<T>,
        cacheLegacyHexStrings: Boolean,
        query: FindQueryBuilder.() -> Unit,
    ): MonkoCursor<Stored<T>> {
        return profile(queryLanguage = FindQueryBuilder.Printed.LANGUAGE) {
            // The query, the count and the explain: each may fail with the server quoting a value.
            sanitisingErrors(collection, "find") { findStored(collection, type, cacheLegacyHexStrings, query) }
        }
    }

    /** Removes every document of [collection] and clears the request's entity cache (ULTRA-00372). */
    suspend fun removeAll(collection: String): RemoveResult = try {
        val coll = database.getCollection<Document>(collection)
        val result = sanitisingErrors(collection, "removeAll") { coll.deleteMany(Document()) }

        RemoveResult(
            count = result.deletedCount,
            query = null,
        )
    } finally {
        // Also when it failed: some documents may be gone
        codec.entityCache.clear()
    }

    /**
     * The keys of 24 hex characters that more than one document of [collection] is stored under: the String and the
     * ObjectId, or Strings differing in letter case (ULTRA-00376). In lower case, sorted. Lookups and saves reach the
     * ObjectId copy, else the lower-case String ([idSort]); a mixed-case copy only by its own spelling. A remove by the
     * key removes every copy it matches. Each needs a clean-up by hand, the Monko docs show how. Reads every `_id`.
     */
    suspend fun findIdFormDuplicates(collection: String): List<String> {
        val hexIds = Filters.or(
            Filters.type("_id", BsonType.OBJECT_ID),
            Filters.regex("_id", "^[0-9a-fA-F]{24}\$"),
        )

        val pipeline = listOf(
            Aggregates.match(hexIds),
            Aggregates.group(Document("\$toLower", Document("\$toString", "\$_id")), Accumulators.sum("count", 1)),
            Aggregates.match(Filters.gt("count", 1)),
            Aggregates.sort(Sorts.ascending("_id")),
        )

        val coll = database.getCollection<Document>(collection)

        return sanitisingErrors(collection, "aggregate") {
            coll.aggregate(pipeline).allowDiskUse(true).toList().map { it.getString("_id") }
        }
    }

    /**
     * Puts [stored], just written to [collection] under [writtenId], into the request's entity cache (ULTRA-00372): a
     * later Ref sees it. The object written is cached as it is, not read back. Keyed by [collection] and the
     * [canonicalKey] of the key written ([keyOf] of [writtenId], else the `_key`); the value keeps its `_key`, and its
     * `_id` is put in [collection] whatever `_id` the caller gave (ULTRA-00376). A legacy key with a slash stays out: a
     * Ref never finds an id with two slashes (ULTRA-00111).
     */
    internal fun <T> remember(collection: String, stored: Stored<T>, writtenId: Any? = null): Stored<T> {
        cacheable(collection, stored, writtenId?.let(::keyOf))?.let { (id, value) -> codec.entityCache.put(id, value) }

        return stored
    }

    /** Puts [stored], read by a query sent after [writeMark], unless written since ([EntityCache.putIfUnwritten]). */
    private fun <T> rememberRead(collection: String, stored: Stored<T>, writeMark: Long): Stored<T> {
        cacheable(collection, stored, null)?.let { (id, value) ->
            codec.entityCache.putIfUnwritten(id, writeMark, value)
        }

        return stored
    }

    /**
     * The cache id and [stored] as the entity cache holds it, see [remember]; null for a legacy key with a slash and
     * for a mixed-case 24-hex key ([canonicalKey]).
     */
    private fun <T> cacheable(collection: String, stored: Stored<T>, writtenKey: String?): Pair<String, Stored<T>>? {
        if (stored._key.contains('/')) return null

        val cacheKey = canonicalKey(writtenKey ?: stored._key) ?: return null
        val id = "$collection/${stored._key}"
        val value = if (stored._id == id) stored else stored.copy(_id = id)

        return "$collection/$cacheKey" to value
    }

    /**
     * Marks the document [key] of [collection] as gone in the request's entity cache (ULTRA-00372), see [remember]:
     * under the [canonicalKey] of [key], and, for a 24-hex key, of its lower case, as a remove by it removes every
     * form.
     */
    internal fun forget(collection: String, key: String) {
        // A mixed-case key has no entry of its own
        val keys = setOfNotNull(canonicalKey(key), key.lowercase().takeIf { ObjectId.isValid(key) })

        keys.forEach { codec.entityCache.put("$collection/$it", null) }
    }

    /** [queryLanguage] is required: each call site states what kind of text it records. */
    private suspend fun <R> profile(queryLanguage: String, block: suspend QueryProfiler.Entry.() -> R): R = profiler.profile(
        connection = getConnectionName(),
        queryLanguage = queryLanguage,
        query = "",
        block = block,
    )

    private fun find(
        collection: String,
        adjust: FindQueryBuilder.() -> Unit = {},
    ): Pair<FindQueryBuilder, FindFlow<Map<String, Any?>>> {
        val coll = database.getCollection<Map<String, Any?>>(collection)

        val queryBuilder = FindQueryBuilder().apply(adjust)

        val flow = coll.find().let { queryBuilder.applyTo(it) }

        return queryBuilder to flow
    }

    private suspend fun <T> QueryProfiler.Entry.findStored(
        collection: String,
        type: TypeRef<T>,
        cacheLegacyHexStrings: Boolean,
        query: FindQueryBuilder.() -> Unit,
    ): MonkoCursor<Stored<T>> {
        val profile = this

        // Before the query is sent: a write to the cache from now on is newer than what it reads
        val writeMark = codec.entityCache.writeMark()

        val found = find(collection, query)
        val builder = found.first
        val flow = found.second

        // Read with a legacy hex String _id: not cached, neither here nor by Cursor.cache() (ULTRA-00376). A read may
        // return it beside its ObjectId copy, and the last one would win the entry. A lookup by key returns only the
        // copy that wins, so it may.
        val uncached: MutableSet<Any?> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

        val storedType = type.wrapWith<Stored<T>>()

        // Placeholders, not `print()`: this text reaches the profiler and so the insights record, and a filter
        // is how a session token or an activation code is looked up. Recorded BEFORE executing, so a failed
        // query keeps its text, as Karango's does.
        val printed = builder.printQuery(collection)
        profile.query = printed.query
        profile.vars = printed.vars

        // The documents first, then their deserialization: measured apart, so the total counts each once
        val documents = profile.measureQuery.async {
            flow.toList()
        }

        val entries = documents.map {
            profile.measureDeserializer {
                val key = keyOf(it["_id"])

                @Suppress("UNCHECKED_CAST")
                val value = codec.awake(type, it) as T

                Stored(
                    _id = "$collection/$key",
                    _key = key,
                    _rev = "",
                    value = value,
                )
            }.let { stored ->
                when (!cacheLegacyHexStrings && isLegacyHexString(it["_id"])) {
                    true -> stored.also(uncached::add)
                    false -> rememberRead(collection, stored, writeMark)
                }
            }
        }

        // Count total matching documents (for pagination) when skip/limit are used: a second query
        val fullCount: Long? = builder.filter?.let { filter ->
            profile.measureQuery.async {
                database.getCollection<Document>(collection).countDocuments(filter)
            }
        }

        val cursor = MonkoCursor(
            entries = entries,
            query = MongoTypedQuery.of(
                type = storedType,
                query = printed.query,
                vars = printed.vars,
            ),
            entityCache = SkippingEntityCache(inner = codec.entityCache, skipped = uncached),
            writeMark = writeMark,
            _fullCount = fullCount,
            _timeMs = 0.0,
            profiler = profile,
        )

        profile.count = cursor.count

        if (profiler.explainQueries) {
            profile.measureExplain.async {
                val explained = flow.explain(ExplainVerbosity.QUERY_PLANNER)
                profile.queryExplained = explained.toPrettyJson()
            }
        }

        return cursor
    }
}
