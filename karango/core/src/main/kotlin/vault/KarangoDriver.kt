package io.peekandpoke.karango.vault

import com.arangodb.ArangoCursorAsync
import com.arangodb.ArangoDBException
import com.arangodb.ArangoDatabaseAsync
import com.arangodb.entity.ArangoDBVersion
import com.arangodb.entity.CollectionType
import com.arangodb.model.AqlQueryOptions
import com.arangodb.model.CollectionCreateOptions
import io.peekandpoke.karango.AqlQueryOptionProvider
import io.peekandpoke.karango.KarangoCursor
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.aql.AqlRootExpression
import io.peekandpoke.karango.aql.AqlStatementBuilderImpl
import io.peekandpoke.karango.aql.AqlTerminalExpr
import io.peekandpoke.karango.buildAqlQuery
import io.peekandpoke.karango.slumber.KarangoCodec
import io.peekandpoke.karango.utils.ArangoDbRequestUtils
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kMapType
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.profiling.NullQueryProfiler
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import io.peekandpoke.ultra.vault.profiling.withholdingValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking

/**
 * Executes AQL queries against ArangoDB and returns typed [KarangoCursor] results.
 *
 * Uses [KarangoCodec] for serializing query variables and deserializing results.
 * Supports query profiling via [QueryProfiler] and logging via [Log].
 */
class KarangoDriver(
    private val lazyCodec: Lazy<KarangoCodec>,
    private val lazyArangoDb: Lazy<ArangoDatabaseAsync>,
    private val lazyProfiler: Lazy<QueryProfiler> = lazy { NullQueryProfiler },
    val log: Log = NullLog,
    val hookScope: VaultHookScope = VaultHookScope.Inline(),
) {
    private companion object {
        /** ArangoDB: a collection of that name exists already. */
        const val DUPLICATE_NAME = 1207
    }

    val codec: KarangoCodec by lazyCodec
    val arangoDb: ArangoDatabaseAsync by lazyArangoDb
    val utils = ArangoDbRequestUtils(arangoDb)
    private val profiler: QueryProfiler by lazyProfiler

    fun withLog(newLog: Log) = KarangoDriver(
        lazyCodec = lazyCodec,
        lazyArangoDb = lazyArangoDb,
        lazyProfiler = lazyProfiler,
        log = newLog,
        hookScope = hookScope,
    )

    fun withProfiler(newProfiler: QueryProfiler) = KarangoDriver(
        lazyCodec = lazyCodec,
        lazyArangoDb = lazyArangoDb,
        lazyProfiler = lazy { newProfiler },
        log = log,
        hookScope = hookScope,
    )

    /**
     * This driver, but the profiler records no values of its queries: for a repository that holds credentials.
     * See `ValuesWithheldQueryProfiler`.
     */
    fun withholdingQueryValues() = KarangoDriver(
        lazyCodec = lazyCodec,
        lazyArangoDb = lazyArangoDb,
        lazyProfiler = lazy { lazyProfiler.value.withholdingValues() },
        log = log,
        hookScope = hookScope,
    )

    private val version: ArangoDBVersion by lazy {
        runBlocking { arangoDb.version.await() }
    }

    fun getDatabaseVersion(): ArangoDBVersion {
        return version
    }

    suspend fun ensureEntityCollection(
        name: String,
        options: CollectionCreateOptions = CollectionCreateOptions().type(CollectionType.DOCUMENT),
    ) {
        val arangoColl = arangoDb.collection(name)

        if (!arangoColl.exists().await()) {
            // IMPORTANT: await the creation future — otherwise ensureIndexes() runs before the
            // collection exists on the server and fails with 404 (collection or view not found) on
            // the first run of a brand-new collection.
            try {
                arangoDb.createCollection(name, options).await()
            } catch (e: ArangoDBException) {
                // Another instance created it since exists() (1207, duplicate name): that is what was wanted
                if (e.errorNum != DUPLICATE_NAME || !arangoColl.exists().await()) throw e
            }
        }
    }

    /**
     * Performs a query and returns a cursor of results
     */
    suspend fun <X> query(builder: AqlStatementBuilderImpl.() -> AqlTerminalExpr<X>): KarangoCursor<X> =
        query(query = buildAqlQuery(builder))

    /**
     * Performs the query and returns a cursor of the results
     */
    suspend fun <T> query(query: AqlTypedQuery<T>): KarangoCursor<T> {

        return profiler.profile(
            connection = "ArangoDB::${arangoDb.name()}",
            queryLanguage = query.queryLanguage,
            query = query.query
        ) { profilerEntry ->

            // Before the query is sent: a write to the cache from now on is newer than what it reads (ULTRA-00372)
            val writeMark = codec.entityCache.writeMark()

            // IMPORTANT: We specifically define the values in the vars as nullable, since they can in fact be null.
            @Suppress("UNCHECKED_CAST")
            val vars = profilerEntry.measureSerializer {
                codec.slumber(kMapType<String, Any?>().type, query.vars) as Map<String, Any?>
            }

            profilerEntry.vars = vars

            // Get the options configured on the query
            val optionsProvider: AqlQueryOptionProvider? = (query.root as? AqlRootExpression<T>)?.builder?.queryOptions

            // Apply the options (preserve count(true) default when no provider is set)
            val options = AqlQueryOptions().count(true).let {
                optionsProvider?.invoke(it) ?: it
            }

            val result = coroutineScope {
                val queryDeferred = async(Dispatchers.IO) {
                    profilerEntry.measureQuery.async {
                        try {
                            arangoDb.query(
                                /* query = */ query.query,
                                /* type = */ Any::class.java,
                                /* bindVars = */ vars,
                                /* options = */ options,
                            ).await()
                        } catch (e: ArangoDBException) {
                            // Not chained: the server's text quotes values (ULTRA-00300).
                            throw KarangoQueryException.of(query = query, error = e)
                        }
                    }
                }

                val explainDeferred = profiler.explainQueries.takeIf { it }?.let {
                    async(Dispatchers.IO) {
                        profilerEntry.measureExplain.async {
                            profilerEntry.queryExplained = utils.explainQuery(query.query, vars)
                        }
                    }
                }

                val results = listOfNotNull(queryDeferred, explainDeferred).awaitAll()

                @Suppress("UNCHECKED_CAST")
                results.first() as ArangoCursorAsync<Any?>
            }

            profilerEntry.count = result.count?.toLong()
            profilerEntry.totalCount = result.extra?.stats?.fullCount

            // return the cursor
            KarangoCursor.create(
                arangoCursor = result,
                query = query,
                codec = codec,
                profiler = profilerEntry,
                writeMark = writeMark,
            )
        }
    }
}
