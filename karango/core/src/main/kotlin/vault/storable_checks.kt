package io.peekandpoke.karango.vault

import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.requireValidIds

/**
 * Returns this storable, or throws [IllegalArgumentException] when it cannot be written into, or removed from, the
 * collection [collection] (ULTRA-00111).
 *
 * The rule of [requireValidIds], and for a [Stored] also a non-empty `_key` without a slash: ArangoDB forbids a slash
 * in a key, so no Arango document has one, legacy or not.
 */
internal fun <S : Storable<*>> S.requireArangoIds(collection: String): S {
    requireValidIds(collection)

    if (this is Stored<*>) {
        require(!_key.contains('/')) { "A document key has no slash" }
        require(_key.isNotEmpty()) { "A stored entity has a key" }
    }

    return this
}
