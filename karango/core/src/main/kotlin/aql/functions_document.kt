@file:Suppress("FunctionName")

package io.peekandpoke.karango.aql

import io.peekandpoke.karango.vault.KarangoRepository
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.reflection.unList
import io.peekandpoke.ultra.vault.requireKeyIn

val DOCUMENT = aqlFunc<Any?>("DOCUMENT")

/**
 * Get a single document by its full id.
 */
inline fun <reified T> DOCUMENT(id: String): AqlExpression<T> =
    DOCUMENT.call(type = kType(), id.aql("id"))

/**
 * Get a single document by its full id and deserialize it to the given cls
 */
fun <T : Any> DOCUMENT(cls: Class<T>, id: String): AqlExpression<T> =
    DOCUMENT.call(type = cls.kType(), id.aql("id"))

/**
 * Get a single document from the given collection by its key or id.
 *
 * An id of another collection, or with more than one slash, throws [IllegalArgumentException] (ULTRA-00111).
 */
fun <T : Any> DOCUMENT(collection: KarangoRepository<T>, id: String): AqlExpression<T> =
    DOCUMENT.call(
        collection.getType().unList,
        "${collection.name}/${id.requireKeyIn(collection.name)}".aql("id")
    )

/**
 * Get a list of documents by their IDs
 */
inline fun <reified T> DOCUMENT(vararg ids: String): AqlExpression<List<T>> =
    DOCUMENT(ids.toList())

/**
 * Get a list of documents by their IDs
 */
inline fun <reified T> DOCUMENT(ids: List<String>): AqlExpression<List<T>> =
    DOCUMENT.call(kType(), ids.aql("ids"))

/**
 * Get a list of documents from the given collection by their keys.
 */
inline fun <reified T : Any> DOCUMENT(collection: KarangoRepository<T>, vararg ids: String) =
    DOCUMENT(collection, ids.toList())

/**
 * Get a list of documents from the given collection by their keys.
 */
fun <T : Any> DOCUMENT(collection: KarangoRepository<T>, ids: List<String>) =
    DOCUMENT(type = collection.getType(), collection.name, ids)

/**
 * Get a list of documents of the given type from the given collection by their keys or ids.
 *
 * An id of another collection, or with more than one slash, throws [IllegalArgumentException] (ULTRA-00111).
 */
fun <T> DOCUMENT(type: TypeRef<List<T>>, collection: String, ids: List<String>): AqlExpression<List<T>> =
    DOCUMENT.call(type = type, ids.map { "$collection/${it.requireKeyIn(collection)}" }.aql("ids"))
