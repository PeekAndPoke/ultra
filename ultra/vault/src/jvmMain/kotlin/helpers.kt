package io.peekandpoke.ultra.vault

import kotlin.reflect.KClass

/**
 * Extracts the document key from an id of the form `"collection/key"`; a string without a slash is already a key.
 *
 * The collection prefix is not checked, see [keyIn] for that. Throws [IllegalArgumentException] for a string with
 * more than one slash: document keys never contain one (ArangoDB forbids it), so such an id is refused (ULTRA-00111).
 */
val String.ensureKey: String
    get() {
        require(hasAtMostOneSlash()) { "An id has at most one slash, a key none" }

        return substringAfter('/')
    }

/**
 * The key this id or key names in the collection [collection], or null when it names no document there.
 *
 * `"key"` and `"collection/key"` give `"key"`. An id of another collection and a string with more than one slash give
 * null, on every backend: a lookup with them finds nothing (ULTRA-00111).
 */
fun String.keyIn(collection: String): String? {
    val slash = indexOf('/')

    return when {
        slash < 0 -> this
        !hasAtMostOneSlash() -> null
        substring(0, slash) != collection -> null
        else -> substring(slash + 1)
    }
}

/**
 * As [keyIn], but throws [IllegalArgumentException] for a string with more than one slash.
 *
 * For removes by id or key: an id of another collection names nothing to remove here (count 0).
 */
fun String.keyInForRemove(collection: String): String? {
    require(hasAtMostOneSlash()) { "An id has at most one slash, a key none" }

    return keyIn(collection)
}

/**
 * The key this id or key names in the collection [collection]; throws [IllegalArgumentException] when it names another
 * collection, has more than one slash, or is an id without a key (`"collection/"`).
 *
 * For writes, and for query builders, given an id or key (ULTRA-00111).
 */
fun String.requireKeyIn(collection: String): String {
    require(hasAtMostOneSlash()) { "An id has at most one slash, a key none" }

    val key = requireNotNull(keyIn(collection)) { "The id names another collection" }
    require(key.isNotEmpty() || !contains('/')) { "The id has no key" }

    return key
}

/**
 * Returns this storable, or throws [IllegalArgumentException] when it cannot be written into [collection]
 * (ULTRA-00111), on every backend:
 *
 * - a [Stored] must be one of [collection]: its `_id` is exactly `"<collection>/<_key>"`. The `_key` is then used
 *   verbatim, even with a slash: legacy Monko documents written before keys were checked.
 * - anything else (a [New]) must have a `_key` without a slash, and an `_id` that is empty, a bare key, or of
 *   [collection].
 */
fun <S : Storable<*>> S.requireValidIds(collection: String): S {
    when (this) {
        is Stored<*> -> require(_id == "$collection/$_key") {
            "A stored entity's _id is its collection and its _key"
        }

        else -> {
            require(!_key.contains('/')) { "A document key has no slash" }
            _id.requireKeyIn(collection)
        }
    }

    return this
}

/** The part of an id after its slash, or null for a string with more than one slash; never throws. */
internal fun String.keyPartOrNull(): String? = if (hasAtMostOneSlash()) substringAfter('/') else null

private fun String.hasAtMostOneSlash() = indexOf('/') == lastIndexOf('/')

/**
 * Filters a collection of [Storable] items, keeping only those whose value is an instance of [T].
 *
 * This only works on already-materialized collections of [Stored] or [New] items.
 *
 * @param cls the target [KClass] -- only used for reification, the parameter itself is unused at runtime.
 * @return a list of [Storable] retyped to the narrower type [T].
 */
inline fun <X : Any, reified T : X> Iterable<Storable<X>>.filterValueIsInstanceOf(
    @Suppress("UNUSED_PARAMETER") cls: KClass<T>,
): List<Storable<T>> {
    @Suppress("UNCHECKED_CAST")
    return filter { it.valueInternal is T } as List<Storable<T>>
}

/**
 * Resolves all items in this collection, returning a list of their wrapped values.
 *
 * This is a convenience for `map { it.resolve() }` that avoids the need for a suspend lambda
 * in regular [List.map] / [Iterable.map] calls.
 *
 * Works for any [Storable] subtype ([Stored], [New], [Ref]).
 */
suspend fun <T> Iterable<Storable<T>>.resolveAll(): List<T> = buildList {
    for (item in this@resolveAll) add(item.resolve())
}

/**
 * Provides non-suspend access to the value of a [Stored] entity.
 *
 * Unlike [Storable.resolve], this does NOT suspend because [Stored] always holds
 * the value eagerly in memory. Use this when you need the value in a non-suspend
 * context such as [List.map], [List.filter], [List.sortedBy], etc.
 */
@Suppress("NOTHING_TO_INLINE")
inline val <T> Stored<T>.value: T get() = valueInternal

/**
 * Provides non-suspend access to the value of a [New] entity.
 *
 * Unlike [Storable.resolve], this does NOT suspend because [New] always holds
 * the value eagerly in memory.
 */
@Suppress("NOTHING_TO_INLINE")
inline val <T> New<T>.value: T get() = valueInternal
