package io.peekandpoke.ultra.vault.profiling

/**
 * Collects timings and metadata for the queries executed through the vault drivers.
 *
 * Installed by the `Ultra_Vault` kontainer module as a dynamic service — one profiler per request —
 * and picked by `VaultConfig.profile`: [DefaultQueryProfiler] when it is on, [NullQueryProfiler]
 * (the default) when it is off. All timings are nanoseconds.
 */
interface QueryProfiler {

    /** Measures how long blocks take, keeping one timing per measured block. */
    interface StopWatch {

        /** Stop watch that runs the block but records nothing. */
        object Null : StopWatch {
            override val entriesNs: List<Long> = emptyList()

            override val totalNs: Long = 0

            override val count: Int = 0

            override operator fun <T> invoke(block: () -> T): T {
                return block()
            }

            override suspend fun <T> async(block: suspend () -> T): T {
                return block()
            }
        }

        /**
         * Stop watch that records the duration of every measured block.
         *
         * Thread-safe: a deferred hook may still record while insights reads it, so every read takes the lock.
         */
        class Impl internal constructor(private val nanoTime: () -> Long) : StopWatch {

            /** Reads `System.nanoTime`. */
            constructor() : this(System::nanoTime)

            private val sync = Any()
            private val recorded = mutableListOf<Long>()

            /** A copy, taken under the lock. */
            override val entriesNs: List<Long> get() = synchronized(sync) { recorded.toList() }

            override val totalNs: Long get() = synchronized(sync) { recorded.sum() }

            override val count: Int get() = synchronized(sync) { recorded.size }

            override operator fun <T> invoke(block: () -> T): T {
                val start = nanoTime()

                // a query that fails is exactly the one worth timing, so record it either way
                try {
                    return block()
                } finally {
                    synchronized(sync) {
                        recorded.add(nanoTime() - start)
                    }
                }
            }

            override suspend fun <T> async(block: suspend () -> T): T {
                val start = nanoTime()

                try {
                    return block()
                } finally {
                    synchronized(sync) {
                        recorded.add(nanoTime() - start)
                    }
                }
            }
        }

        /** Duration of each measured block in nanoseconds, in the order the blocks finished. */
        @Suppress("MemberVisibilityCanBePrivate")
        val entriesNs: List<Long>

        /** Sum of [entriesNs] in nanoseconds. */
        val totalNs get() = entriesNs.sum()

        /** Number of blocks measured. */
        val count get() = entriesNs.size

        /** Measures [block] and returns its result. */
        operator fun <T> invoke(block: () -> T): T

        /** Measures the suspending [block] and returns its result. */
        suspend fun <T> async(block: suspend () -> T): T
    }

    /** Timings and metadata of a single query. */
    interface Entry {

        /** Entry that accepts every value and discards it. Handed out by [NullQueryProfiler]. */
        object Null : Entry {
            override var query: String? get() = null; set(_) {}

            override var vars: Map<String, Any?>? get() = null; set(_) {}

            override var count: Long? get() = null; set(_) {}

            override var totalCount: Long? get() = null; set(_) {}

            override var queryExplained: String? get() = null; set(_) {}

            override val measureQuery: StopWatch = StopWatch.Null
            override val measureIterator: StopWatch = StopWatch.Null
            override val measureSerializer: StopWatch = StopWatch.Null
            override val measureDeserializer: StopWatch = StopWatch.Null
            override val measureExplain: StopWatch = StopWatch.Null
        }

        /**
         * Entry that records everything the driver reports.
         *
         * @param connection Name of the database connection, e.g. `ArangoDB::my-db`.
         * @param queryLanguage Language of [query], e.g. `aql` or `json`.
         */
        class Impl internal constructor(
            val connection: String,
            val queryLanguage: String,
            override var query: String?,
            nanoTime: () -> Long,
        ) : Entry {

            constructor(
                connection: String,
                queryLanguage: String,
                query: String? = null,
            ) : this(connection = connection, queryLanguage = queryLanguage, query = query, nanoTime = System::nanoTime)

            /** Set by [ValuesWithheldQueryProfiler] before the driver reports anything; see [Entry.valuesWithheld]. */
            override var valuesWithheld: Boolean = false

            /** When [valuesWithheld], only the names are kept: every value is dropped on the way in. */
            override var vars: Map<String, Any?>? = null
                set(value) {
                    field = if (valuesWithheld) value?.mapValues { null } else value
                }

            /** The number of results returned */
            override var count: Long? = null

            /** The total number of results matching the query */
            override var totalCount: Long? = null

            /** The query plan as returned by EXPLAIN. Dropped when [valuesWithheld]: the database fills it with them. */
            override var queryExplained: String? = null
                set(value) {
                    field = if (valuesWithheld) null else value
                }

            override val measureQuery: StopWatch.Impl = StopWatch.Impl(nanoTime)
            override val measureIterator: StopWatch.Impl = StopWatch.Impl(nanoTime)
            override val measureSerializer: StopWatch.Impl = StopWatch.Impl(nanoTime)
            override val measureDeserializer: StopWatch.Impl = StopWatch.Impl(nanoTime)
            override val measureExplain: StopWatch.Impl = StopWatch.Impl(nanoTime)
        }

        /**
         * True when the query came through a driver that withholds its values ([withholdingValues]): a repository
         * that holds credentials. [vars] then keeps only the names, and [queryExplained] stays null.
         */
        val valuesWithheld: Boolean get() = false

        /** The query as sent to the database */
        var query: String?

        /** The bind variables of [query] */
        var vars: Map<String, Any?>?

        /** The number of results returned */
        var count: Long?

        /** The total number of results matching the query */
        var totalCount: Long?

        /** The query plan as returned by EXPLAIN. Only filled when [QueryProfiler.explainQueries] is on. */
        var queryExplained: String?

        /**
         * The work done in sequence for the caller, in nanoseconds: query, fetching, serialization and
         * deserialization, each counted once. [measureExplain] is not added: Karango runs the EXPLAIN beside the
         * query, Monko after the read; either way it is not in the total.
         */
        val totalNs: Long
            get() = measureQuery.totalNs +
                    measureIterator.totalNs +
                    measureSerializer.totalNs +
                    measureDeserializer.totalNs

        /**
         * Time spent executing the query on the database, until its first results are there. A second query of the
         * same read, such as Monko's count of a filtered find, is a second timing.
         */
        val measureQuery: StopWatch

        /**
         * Time spent waiting for further results after the first ones: Karango's later batches, and each wait of a
         * Monko find for documents not yet arrived. Fetching that runs while the caller deserializes is not counted
         * (Monko reads ahead), so Monko's and Karango's figures are not directly comparable.
         */
        val measureIterator: StopWatch

        /** Time spent serialising the query's bind variables. */
        val measureSerializer: StopWatch

        /** Time spent turning the raw results into entities. */
        val measureDeserializer: StopWatch

        /** Time spent on the EXPLAIN round trip, not part of [totalNs]. Zero unless [QueryProfiler.explainQueries] is on. */
        val measureExplain: StopWatch
    }

    /**
     * Whether drivers should also ask the database to EXPLAIN each query.
     *
     * Costs one extra round trip per query. Honoured by the Karango and Monko drivers.
     */
    val explainQueries: Boolean

    /** All entries recorded so far, in the order the queries were started. */
    val entries: List<Entry>

    /**
     * Runs [block] with the [Entry] that collects the timings of one query.
     *
     * @param connection Name of the database connection, e.g. `ArangoDB::my-db`.
     * @param queryLanguage Language of [query], e.g. `aql` or `json`.
     * @param query The query text. Drivers that only build it later pass an empty string here and
     *   set [Entry.query] instead.
     */
    suspend fun <R> profile(
        connection: String,
        queryLanguage: String,
        query: String,
        block: suspend (Entry) -> R,
    ): R
}
