package io.peekandpoke.ultra.vault.slumber

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException

/**
 * Slumber codec for [Ref] instances.
 *
 * **Awaking:** expects a document-id string (e.g. `"collection/key"`) and returns a lazy [Ref].
 * The actual entity lookup is deferred to the [Ref.resolve] call, which runs in a suspend context.
 * No `runBlocking` — the caller pays for the resolution on their own coroutine.
 *
 * Awaking returns `null` when the incoming data is not a String or [VaultSlumberModule.DatabaseKey] is absent from
 * the context attributes. [VaultSlumberModule] wraps this codec for a non-nullable `Ref`, so there the `null` becomes
 * an `AwakerException` naming the field's path; a nullable `Ref?` awakes to `null`.
 *
 * Failures surface only at resolve time, as [VaultException]. A malformed id is refused before the entity cache is
 * asked, checked in this order: no collection prefix (the message names nothing), a collection without a repository
 * (names the collection), an empty key or a key with a slash (name the collection). These messages never contain the
 * key. A well-formed id without a document gives "Referenced entity not found: <id>", which quotes the whole id.
 * [VaultException] extends `Throwable`, not `Exception`, so a surrounding `catch (e: Exception)` does NOT catch it.
 *
 * The repository is the one the id's prefix names, so a ref never resolves in another collection (ULTRA-00111). The
 * entity cache is asked under the repository's [Repository.canonicalId] of the id, and skipped when that is null; an
 * entity found under another spelling of the id resolves with the Ref's own `_id` and key.
 *
 * **Slumbering:** serializes a [Ref] back to its `_id` string; any other input slumbers to `null`.
 */
object RefCodec : Awaker, Slumberer {

    override fun awake(data: Any?, context: Awaker.Context): Any? {

        if (data !is String) {
            return null
        }

        val database = context.attributes[VaultSlumberModule.DatabaseKey] ?: return null
        val cache = context.attributes[VaultSlumberModule.EntityCacheKey] ?: NullEntityCache

        // Lazy — the suspend resolver is stored, NOT executed during awake().
        // Resolution happens when the user calls ref.resolve() or ref() in a suspend context.
        @Suppress("UNCHECKED_CAST")
        return Ref.lazy(_id = data) {
            val coll = data.substringBefore('/', missingDelimiterValue = "")

            if (coll.isEmpty()) {
                throw VaultException("A ref id has no collection prefix")
            }

            val repo = database.getRepositoryOrNull(coll)
                ?: throw VaultException("A ref id names the collection '$coll', which has no repository")

            val key = data.substringAfter('/')

            if (key.isEmpty()) {
                throw VaultException("A ref id of the collection '$coll' has an empty key")
            }

            // Keys never contain a slash (ULTRA-00111); looking such an id up would only report it as not found
            if (key.contains('/')) {
                throw VaultException("A ref id of the collection '$coll' has a slash in its key")
            }

            // Keyed as the repository spells the id, so two spellings of one document share the entry; an id without
            // a shared entry is looked up each time (ULTRA-00376)
            val found = when (val cacheId = repo.canonicalId(data)) {
                null -> repo.findById(data)
                else -> cache.getOrPutAsync(cacheId) { repo.findById(data) }
            }
            val storable = found as? Storable<Any> ?: throw VaultException("Referenced entity not found: $data")

            // Another spelling of the same document: the Ref keeps its own identity, which reaches it on a save
            when (storable._id) {
                data -> storable
                else -> Stored(value = storable.resolve(), _id = data, _key = key, _rev = storable._rev)
            }
        }
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? = when (data) {
        is Ref<*> -> data._id
        else -> null
    }
}
