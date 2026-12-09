package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.ExperimentalExtendedContracts
import kotlin.contracts.contract
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType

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
        internal fun KClass<*>.createType(): KType = class2type.get(this.java)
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
     * Awakes the input once; the reported error names the failing path.
     */
    // TODO(scan): the contract below is unsound - `awake(typeOf<Unit>(), 1)` and
    //  `awake(typeOf<Int?>(), "abc")` both return null for non-null data.
    @OptIn(ExperimentalContracts::class, ExperimentalExtendedContracts::class)
    fun awake(type: KType, data: Any?): Any? {
        contract {
            (data != null) implies (returnsNotNull())
        }

        return awakeInternal(type, data)
    }

    /** Returns the [Slumberer] registered for the given [type]. Throws if no slumberer is found. */
    fun getSlumberer(type: KType): Slumberer = config.getSlumberer(type)

    /** Nested awake against an approximated type; see `Codec.Companion.createType` for the approximation. */
    internal fun <T : Any> awake(type: KClass<T>, data: Any?, context: Awaker.Context): T? {
        @Suppress("UNCHECKED_CAST")
        return awake(type.createType(), data, context) as T?
    }

    /** Nested awake that reuses the caller's [context], so path tracking and logs keep accumulating. */
    internal fun awake(type: KType, data: Any?, context: Awaker.Context): Any? {
        return getAwaker(type).awake(data, context)
    }

    // TODO(scan): `as? T?` is erased and never checks anything (B6, F8).
    private fun <T> awakeInternal(type: KType, data: Any?): T? {

        val awaker = getAwaker(type)

        @Suppress("UNCHECKED_CAST")
        return try {
            awaker.awake(data, createAwakerContext(type))
        } catch (e: SlumberException) {
            e.recordStackTraceOnce()
            throw e
        } as? T?
    }

    /**
     * Serializes [data] as the given [targetType], throwing [SlumbererException] on failure.
     *
     * Slumbers the value once; the reported error names the failing path.
     */
    // TODO(scan): the contract below is unsound - `slumber(typeOf<Unit>(), 1)` and
    //  `slumber(typeOf<Int?>(), "abc")` both return null for non-null data.
    @OptIn(ExperimentalContracts::class, ExperimentalExtendedContracts::class)
    fun slumber(targetType: KType, data: Any?): Any? {
        contract {
            (data != null) implies (returnsNotNull())
        }

        return slumberInternal(targetType, data)
    }

    /** Nested slumber that picks the slumberer from the RUNTIME class of [data] (`Nothing` when null). */
    // TODO(scan): the `T` here is the SOURCE type, but the returned value is raw data (Map/List/scalar),
    //  and the cast is unchecked - a caller that names T gets a silently mistyped reference.
    internal fun <T : Any> slumber(data: Any?, context: Slumberer.Context): T? {
        val cls = when {
            data != null -> data::class
            else -> Nothing::class
        }

        @Suppress("UNCHECKED_CAST")
        return slumber(cls, data, context) as T?
    }

    /** Nested slumber against an approximated type; see `Codec.Companion.createType` for the approximation. */
    internal fun <T : Any> slumber(type: KClass<T>, data: Any?, context: Slumberer.Context): T? {
        @Suppress("UNCHECKED_CAST")
        return slumber(type.createType(), data, context) as T?
    }

    /** Nested slumber that reuses the caller's [context], so path tracking keeps accumulating. */
    internal fun slumber(type: KType, data: Any?, context: Slumberer.Context): Any? {
        return getSlumberer(type).slumber(data, context)
    }

    private fun <T> slumberInternal(type: KType, data: Any?): T? {

        val slumberer = getSlumberer(type)

        @Suppress("UNCHECKED_CAST")
        return try {
            slumberer.slumber(data, createSlumbererContext())
        } catch (e: SlumberException) {
            e.recordStackTraceOnce()
            throw e
        } as? T?
    }
}
