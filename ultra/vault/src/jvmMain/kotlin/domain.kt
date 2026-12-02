@file:Suppress("PropertyName", "detekt:VariableNaming")

package io.peekandpoke.ultra.vault

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName

/**
 * Base sealed class for all document wrappers in the Vault persistence layer.
 *
 * A [Storable] wraps a domain value of type [T] together with database metadata
 * (`_id`, `_key`, `_rev`). Subclasses represent different lifecycle stages:
 * - [Stored] -- a persisted entity loaded from the database
 * - [Ref] -- a lazy reference to a persisted entity, resolved via [resolve] / [invoke]
 * - [New] -- an entity that has not yet been persisted
 *
 * Access the wrapped value via [resolve] (suspend) or [invoke] (shorthand).
 * For [Stored] and [New], resolution is instant. For [Ref], it may suspend to load from the database.
 */
sealed class Storable<out T> {

    /** The database id in the form "collection/key" of the document */
    abstract val _id: String

    /** The database key of the document */
    abstract val _key: String

    /** The revision of the document */
    abstract val _rev: String

    /** Resolves the wrapped value. Instant for [Stored]/[New], may suspend for [Ref]. */
    abstract suspend fun resolve(): T

    /** Shorthand for [resolve]. */
    suspend operator fun invoke(): T = resolve()

    /** Alias for [resolve]. */
    suspend fun value(): T = resolve()

    /** The name of the collection the document is stored in */
    val collection get() = _id.split("/").first()

    /** Converts to a [Ref] wrapping the already-resolved value. */
    val asRef: Ref<T>
        get() = Ref.eager(valueInternal, _id, _key, _rev)

    /** Converts to a [Stored] */
    val asStored: Stored<T>
        get() = Stored(valueInternal, _id, _key, _rev)

    /**
     * Converts to Stored<X> where [X] : [T] by mapping the value with [fn].
     */
    abstract fun <X : @UnsafeVariance T> modify(fn: (oldValue: T) -> X): Storable<X>

    /**
     * Suspending variant of [modify] that allows the mapping function to perform async work.
     *
     * For [Stored] / [New], [fn] is awaited immediately. For [Ref], [fn] runs lazily when
     * the resulting ref is resolved (same laziness as [modify]).
     */
    abstract suspend fun <X : @UnsafeVariance T> modifyAsync(fn: suspend (oldValue: T) -> X): Storable<X>

    /**
     * Converts to Stored<X> where [X] : [T] by setting the [newValue].
     */
    abstract fun <X : @UnsafeVariance T> withValue(newValue: X): Storable<X>

    /**
     * Transforms to Storable<N> where [N] has no relation to [T]
     */
    abstract fun <N> transform(fn: (current: T) -> N): Storable<N>

    /**
     * Suspending variant of [transform] that allows the mapping function to perform async work.
     *
     * For [Stored] / [New], [fn] is awaited immediately. For [Ref], [fn] runs lazily when
     * the resulting ref is resolved (same laziness as [transform]).
     */
    abstract suspend fun <N> transformAsync(fn: suspend (current: T) -> N): Storable<N>

    /**
     * Checks if this [Storable] has the same id as the [other]
     *
     * An unsaved entity has an empty [_id] and is never considered the same as anything, including
     * another unsaved entity — otherwise every [New] would compare equal to every other.
     */
    infix fun hasSameIdAs(other: Storable<@UnsafeVariance T>?) =
        other != null && _id.isNotEmpty() && _id == other._id

    /**
     * Checks if this [Storable] has another id as the [other]
     */
    infix fun hasOtherIdThan(other: Storable<@UnsafeVariance T>?) = !hasSameIdAs(other)

    /**
     * Checks if this [Storable] has an id that is equal to one of the [others]
     *
     * An unsaved entity matches nothing — see [hasSameIdAs].
     */
    infix fun hasIdIn(others: List<Storable<@UnsafeVariance T>>) = others.any { this hasSameIdAs it }

    /**
     * Internal non-suspend value access for subclasses that always have the value available.
     *
     * Must only be called on [Stored] and [New]. Calling on [Ref] that hasn't been resolved throws.
     */
    @PublishedApi
    internal abstract val valueInternal: T
}

/**
 * Represents a persisted entity that has been loaded from the database.
 *
 * A [Stored] carries the full database metadata ([_id], [_key], [_rev]) alongside
 * the domain [_value]. It is the most common wrapper returned by repository queries.
 *
 * Use [modify] or [withValue] to create a copy with an updated value while preserving
 * the database identity, and [castTyped] / [castUntyped] for safe downcasting of the value.
 */
@SerialName(Stored.SERIAL_NAME)
data class Stored<out T>(
    @PublishedApi internal val _value: T,
    override val _id: String,
    override val _key: String = _id.ensureKey,
    override val _rev: String = "",
) : Storable<T>() {

    companion object {
        const val SERIAL_NAME = "stored"

        /** Creates a Stored wrapping the given [value] with database metadata. */
        operator fun <T> invoke(value: T, _id: String, _key: String = _id.ensureKey, _rev: String = ""): Stored<T> =
            Stored(_value = value, _id = _id, _key = _key, _rev = _rev)
    }

    @PublishedApi
    override val valueInternal: T get() = _value

    override suspend fun resolve(): T = _value

    override fun <X : @UnsafeVariance T> modify(fn: (oldValue: T) -> X): Stored<X> {
        return withValue(fn(_value))
    }

    override suspend fun <X : @UnsafeVariance T> modifyAsync(fn: suspend (oldValue: T) -> X): Stored<X> {
        return withValue(fn(_value))
    }

    override fun <X : @UnsafeVariance T> withValue(newValue: X): Stored<X> {
        return Stored(
            _value = newValue,
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    override fun <N> transform(fn: (current: T) -> N): Stored<N> {
        return Stored(
            _value = fn(_value),
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    override suspend fun <N> transformAsync(fn: suspend (current: T) -> N): Stored<N> {
        return Stored(
            _value = fn(_value),
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    /**
     * Safely casts the value to [X] where [X] must be a subtype of [T].
     *
     * @return this instance retyped as `Stored<X>`, or `null` if the value is not an instance of [X].
     */
    inline fun <reified X : @UnsafeVariance T> castTyped(): Stored<X>? {
        @Suppress("UNCHECKED_CAST")
        return when (_value) {
            is X -> this as Stored<X>
            else -> null
        }
    }

    /**
     * Casts the value to an unrelated type [X].
     *
     * Unlike [castTyped], there is no compile-time relationship required between [T] and [X].
     *
     * @return this instance retyped as `Stored<X>`, or `null` if the value is not an instance of [X].
     */
    inline fun <reified X> castUntyped(): Stored<X>? {
        @Suppress("UNCHECKED_CAST")
        return when (_value) {
            is X -> this as Stored<X>
            else -> null
        }
    }
}

/**
 * A lazy reference to a persisted entity, identified by its [_id].
 *
 * The actual value is resolved on first [resolve] / [invoke] call via the suspend [resolver]
 * and then cached. This is useful for relationships between entities where eager loading
 * is undesirable.
 *
 * [Ref] is typically created during deserialization by [io.peekandpoke.ultra.vault.slumber.RefCodec].
 * Use [Ref.eager] for already-loaded values, and [Ref.lazy] for deferred resolution.
 *
 * Equality is based on [_id] only — two Refs with the same non-empty ID are equal regardless of
 * their resolution state. A Ref with an empty `_id` equals only itself.
 */
@SerialName(Ref.SERIAL_NAME)
class Ref<out T> private constructor(
    override val _id: String,
    private val resolver: suspend () -> Storable<T>,
    initialCache: Storable<T>?,
) : Storable<T>() {

    /**
     * Creates a ref that resolves through [resolver] on first access.
     *
     * [resolver] must return a [Storable] whose `_id` equals [_id] — nothing enforces this, and a
     * mismatch produces a ref that reports one id while carrying another entity.
     */
    constructor(_id: String, resolver: suspend () -> Storable<T>) : this(_id, resolver, null)

    companion object {
        const val SERIAL_NAME = "ref"

        /**
         * Wraps an already-loaded value. Used by [Storable.asRef], tests, save paths.
         *
         * The value is pre-seeded into the cache, so the non-suspend accessors ([Storable.asStored],
         * [_key], [_rev]) work without calling [resolve] first.
         */
        fun <T> eager(value: T, _id: String, _key: String, _rev: String): Ref<T> {
            val stored = Stored(value, _id, _key, _rev)
            return Ref(_id = _id, resolver = { stored }, initialCache = stored)
        }

        /** Creates a lazy ref resolved on first access. Used by RefCodec during deserialization. */
        fun <T> lazy(_id: String, resolver: suspend () -> Storable<T>): Ref<T> =
            Ref(_id, resolver)
    }

    private val mutex = Mutex()

    @Volatile
    private var _cached: Storable<T>? = initialCache

    @PublishedApi
    override val valueInternal: T
        get() {
            // Checks the cache itself, not its value: a held value may be null for a nullable T
            val cached = _cached ?: throw IllegalStateException("Ref($_id) not yet resolved. Call resolve() first.")

            return cached.valueInternal
        }

    override suspend fun resolve(): T {
        // Fast path: already resolved
        _cached?.let { return it.resolve() }

        // Slow path: resolve under mutex to ensure single resolver call.
        // NOTE: The mutex is non-reentrant. The resolver must NOT call resolve() on this same Ref instance.
        return mutex.withLock {
            _cached?.let { return it.resolve() }
            val result = resolver()
            _cached = result
            result.resolve()
        }
    }

    /**
     * The key of the resolved entity, falling back to the one embedded in [_id]; empty for an id with more than one
     * slash, which a ref awoken by `RefCodec` refuses at resolve time (ULTRA-00111, ULTRA-00374).
     */
    override val _key: String get() = _cached?._key ?: _id.keyPartOrNull() ?: ""

    override val _rev: String get() = _cached?._rev ?: ""

    override fun equals(other: Any?): Boolean =
        this === other || (other is Ref<*> && _id.isNotEmpty() && _id == other._id)

    override fun hashCode(): Int = _id.hashCode()

    override fun toString(): String = "Ref(_id=$_id)"

    override fun <X : @UnsafeVariance T> modify(fn: (oldValue: T) -> X): Ref<X> {
        val self = this
        return lazy(_id) {
            val resolved = self.resolve()
            Stored(fn(resolved), _id, _key, _rev)
        }
    }

    override suspend fun <X : @UnsafeVariance T> modifyAsync(fn: suspend (oldValue: T) -> X): Ref<X> {
        val self = this
        return lazy(_id) {
            val resolved = self.resolve()
            Stored(fn(resolved), _id, _key, _rev)
        }
    }

    override fun <X : @UnsafeVariance T> withValue(newValue: X): Ref<X> =
        eager(newValue, _id, _key, _rev)

    override fun <N> transform(fn: (current: T) -> N): Ref<N> {
        val self = this
        return lazy(_id) {
            val resolved = self.resolve()
            Stored(fn(resolved), _id, _key, _rev)
        }
    }

    override suspend fun <N> transformAsync(fn: suspend (current: T) -> N): Ref<N> {
        val self = this
        return lazy(_id) {
            val resolved = self.resolve()
            Stored(fn(resolved), _id, _key, _rev)
        }
    }

    /**
     * Safely casts the resolved value to [X] where [X] must be a subtype of [T].
     *
     * NOTE: This resolves the Ref if not already cached.
     *
     * @return this instance retyped as `Ref<X>`, or `null` if the value is not an instance of [X].
     */
    suspend inline fun <reified X : @UnsafeVariance T> castTyped(): Ref<X>? {
        val resolved = resolve()
        @Suppress("UNCHECKED_CAST")
        return when (resolved) {
            is X -> this as Ref<X>
            else -> null
        }
    }

    /**
     * Casts the resolved value to an unrelated type [X].
     *
     * NOTE: This resolves the Ref if not already cached.
     *
     * @return this instance retyped as `Ref<X>`, or `null` if the value is not an instance of [X].
     */
    suspend inline fun <reified X> castUntyped(): Ref<X>? {
        val resolved = resolve()
        @Suppress("UNCHECKED_CAST")
        return when (resolved) {
            is X -> this as Ref<X>
            else -> null
        }
    }
}

/**
 * Represents a new, unsaved entity that has not yet been persisted to the database.
 *
 * A [New] wraps a domain value with empty metadata by default. It is passed to
 * repository insert methods and becomes a [Stored] once persisted.
 */
@SerialName(New.SERIAL_NAME)
data class New<out T>(
    @PublishedApi internal val _value: T,
    override val _id: String = "",
    override val _key: String = "",
    override val _rev: String = "",
) : Storable<T>() {

    companion object {
        const val SERIAL_NAME = "new"

        /** Creates a New wrapping the given [value]. */
        operator fun <T> invoke(value: T, _id: String = "", _key: String = "", _rev: String = ""): New<T> =
            New(_value = value, _id = _id, _key = _key, _rev = _rev)
    }

    @PublishedApi
    override val valueInternal: T get() = _value

    override suspend fun resolve(): T = _value

    override fun <X : @UnsafeVariance T> modify(fn: (oldValue: T) -> X): New<X> {
        return withValue(fn(_value))
    }

    override suspend fun <X : @UnsafeVariance T> modifyAsync(fn: suspend (oldValue: T) -> X): New<X> {
        return withValue(fn(_value))
    }

    override fun <X : @UnsafeVariance T> withValue(newValue: X): New<X> {
        return New(
            _value = newValue,
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    override fun <N> transform(fn: (current: T) -> N): New<N> {
        return New(
            _value = fn(_value),
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    override suspend fun <N> transformAsync(fn: suspend (current: T) -> N): New<N> {
        return New(
            _value = fn(_value),
            _id = _id,
            _key = _key,
            _rev = _rev,
        )
    }

    /**
     * Safely casts the value to [X] where [X] must be a subtype of [T].
     *
     * @return this instance retyped as `New<X>`, or `null` if the value is not an instance of [X].
     */
    inline fun <reified X : @UnsafeVariance T> castTyped(): New<X>? {
        @Suppress("UNCHECKED_CAST")
        return when (_value) {
            is X -> this as New<X>
            else -> null
        }
    }

    /**
     * Casts the value to an unrelated type [X].
     *
     * @return this instance retyped as `New<X>`, or `null` if the value is not an instance of [X].
     */
    inline fun <reified X> castUntyped(): New<X>? {
        @Suppress("UNCHECKED_CAST")
        return when (_value) {
            is X -> this as New<X>
            else -> null
        }
    }
}
