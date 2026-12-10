package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.ExperimentalExtendedContracts
import kotlin.contracts.contract
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.full.withNullability

/**
 * Orchestrates serialization (slumber) and deserialization (awake) using a [SlumberConfig].
 *
 * Every call runs once, with a fresh [Awaker.Context] / [Slumberer.Context] that tracks the path (rendered only on
 * error, e.g. `root.items[2].name`) and enforces [SlumberConfig.maxDepth]. A failure is an [AwakerException] /
 * [SlumbererException] naming the path; its stack trace is recorded when it leaves the codec.
 *
 * Use [Codec.default] for standard usage with built-in type support.
 */
@Suppress("Detekt:TooManyFunctions")
open class Codec(
    val config: SlumberConfig,
) {
    companion object {
        /**
         * The approximated [KType] per class. A [ClassValue]: safe for concurrent use, and it holds no class
         * strongly, so it pins no ClassLoader.
         */
        private val class2type = object : ClassValue<KType>() {
            override fun computeValue(type: Class<*>): KType {
                val cls = type.kotlin

                return cls.createType(
                    cls.typeParameters.map { KTypeProjection.invariant(it.upperBounds[0]) }
                )
            }
        }

        /** Default codec: primitives, collections, data classes, datetime, enums and polymorphism. */
        val default = Codec(
            config = SlumberConfig.default
        )

        /**
         * Memoised, non-nullable [KType] for this class, with every type parameter projected
         * invariantly onto its first upper bound (so `Box<T>` becomes `Box<Any?>`).
         *
         * Only an approximation: any call site that has the real type arguments should pass a [KType].
         */
        // `Nothing::class.java` is `Void`, whose KClass equals `Nothing::class`, so `Nothing` needs no special case.
        // Not named `createType`, which would shadow `kotlin.reflect.full.createType` (P1A-16).
        internal fun KClass<*>.approximatedType(): KType = class2type.get(this.java)
    }

    /** Attributes handed to every [Awaker.Context] / [Slumberer.Context] this codec creates. */
    val attributes: TypedAttributes = config.attributes

    /** A fresh context for one awake call rooted at [rootType]: path, depth budget and its own log buffer. */
    fun createAwakerContext(rootType: KType?): Awaker.Context = AwakerContext.root(this, rootType)

    /** A fresh context for one slumber call: path and depth budget. */
    fun createSlumbererContext(): Slumberer.Context = SlumbererContext.root(this)

    /** A fresh context; there is one pass only since ULTRA-00340 F2. Kept for ULTRA-00382 (vault tests). */
    @Deprecated("One pass only", ReplaceWith("createAwakerContext(null)"))
    val firstPassAwakerContext: Awaker.Context
        get() = createAwakerContext(null)

    /** A fresh context; there is one pass only since ULTRA-00340 F2. */
    @Deprecated("One pass only", ReplaceWith("createAwakerContext(rootType)"))
    fun createSecondPassAwakerContext(rootType: KType): Awaker.Context = createAwakerContext(rootType)

    /** A fresh context; there is one pass only since ULTRA-00340 F2. Kept for ULTRA-00382 (vault tests). */
    @Deprecated("One pass only", ReplaceWith("createSlumbererContext()"))
    val firstPassSlumbererContext: Slumberer.Context
        get() = createSlumbererContext()

    /** A fresh context; there is one pass only since ULTRA-00340 F2. */
    @Deprecated("One pass only", ReplaceWith("createSlumbererContext()"))
    val secondPassSlumbererContext: Slumberer.Context
        get() = createSlumbererContext()

    /**
     * Returns the [Awaker] for [type]; a type no module handles gets a fallback that reads only a null
     * (see [SlumberConfig.getAwaker]).
     */
    fun getAwaker(type: KType): Awaker = config.getAwaker(type)

    /**
     * Deserializes [data] into an object of the given [type], throwing [AwakerException] on failure.
     *
     * Strict: a present value that cannot be read is an error at any depth, under a nullable type too.
     *
     * Awakes the input once; the reported error names the failing path.
     */
    @OptIn(ExperimentalContracts::class, ExperimentalExtendedContracts::class)
    fun awake(type: KType, data: Any?): Any? {
        // Sound since decision 1: a present value never awakes to null (B2).
        contract {
            (data != null) implies (returnsNotNull())
        }

        return awakeInternal(type, data)
    }

    /** Returns the [Slumberer] registered for the given [type]. Throws if no slumberer is found. */
    fun getSlumberer(type: KType): Slumberer = config.getSlumberer(type)

    /**
     * Nested awake against an approximated type; see `Codec.Companion.approximatedType` for the approximation. The
     * result is checked against [type] (`checkedAwoken`, B11).
     */
    internal fun <T : Any> awake(type: KClass<T>, data: Any?, context: Awaker.Context): T? {
        val approximated = type.approximatedType()

        @Suppress("UNCHECKED_CAST")
        return checkedAwoken(approximated, awake(approximated, data, context)) as T?
    }

    /**
     * Nested awake that reuses the caller's [context], so path tracking and logs keep accumulating.
     *
     * Strict (ULTRA-00340 decision 1): a present value that the awaker turns into null is an [AwakerException],
     * whatever the module and whether [type] is nullable or not; only a null input may give null.
     */
    internal fun awake(type: KType, data: Any?, context: Awaker.Context): Any? {
        return awake(getAwaker(type), type, data, context)
    }

    /** As [awake], with the [awaker] of [type] resolved by the caller once for many values (P4A-9). */
    internal fun awake(awaker: Awaker, type: KType, data: Any?, context: Awaker.Context): Any? {
        refuseBigInteger(type, data, context)

        return awaker.awake(data, context).also { checkPresent(type, data, it, context) }
    }

    /** An integer beyond the Long range is not read, whatever the target (decision 54). */
    private fun refuseBigInteger(type: KType, data: Any?, context: Awaker.Context) {
        if (isBeyondLong(data)) {
            context.reject(input = data, expectedType = type, reason = BIG_INTEGER_REASON, recoverable = false)
        }
    }

    /** Throws when [data] was present but awoke to null; see [awake]. */
    private fun checkPresent(type: KType, data: Any?, result: Any?, context: Awaker.Context) {
        if (result == null && data != null) {
            context.reject(input = data, expectedType = type.withNullability(false))
        }
    }

    private fun awakeInternal(type: KType, data: Any?): Any? {

        val awaker = getAwaker(type)

        return try {
            val context = createAwakerContext(type)
            refuseBigInteger(type, data, context)
            awaker.awake(data, context).also { checkPresent(type, data, it, context) }
        } catch (e: SlumberException) {
            e.recordStackTraceOnce()
            throw e
        }
    }

    /**
     * Serializes [data] as the given [targetType], throwing [SlumbererException] on failure.
     *
     * Slumbers the value once; the reported error names the failing path. A non-null value may slumber to null
     * (`Unit`, `JsonNull`), so the result is nullable without a contract (B2).
     */
    fun slumber(targetType: KType, data: Any?): Any? {
        return slumberInternal(targetType, data)
    }

    /** Nested slumber that picks the slumberer from the RUNTIME class of [data]; a null is written as null (P1A-11). */
    internal fun slumber(data: Any?, context: Slumberer.Context): Any? {
        if (data == null) return null

        return slumber(data::class, data, context)
    }

    /** Nested slumber against an approximated type; see `Codec.Companion.approximatedType` for the approximation. */
    internal fun slumber(type: KClass<*>, data: Any?, context: Slumberer.Context): Any? {
        return slumber(type.approximatedType(), data, context)
    }

    /** Nested slumber that reuses the caller's [context], so path tracking keeps accumulating. */
    internal fun slumber(type: KType, data: Any?, context: Slumberer.Context): Any? {
        return getSlumberer(type).slumber(data, context)
    }

    private fun slumberInternal(type: KType, data: Any?): Any? {

        val slumberer = getSlumberer(type)

        return try {
            slumberer.slumber(data, createSlumbererContext())
        } catch (e: SlumberException) {
            e.recordStackTraceOnce()
            throw e
        }
    }
}
