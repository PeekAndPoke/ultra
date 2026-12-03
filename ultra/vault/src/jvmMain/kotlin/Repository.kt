package io.peekandpoke.ultra.vault

import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.lang.Aliased
import io.peekandpoke.ultra.vault.lang.Expression
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.reflect.KClass
import kotlin.reflect.KClassifier
import kotlin.reflect.full.isSubclassOf

/**
 * A collection of entities of type [T], backed by a database driver such as Karango or Monko.
 *
 * Doubles as an [Expression] over `List<T>`, so a repository can be used directly as the source of a
 * query in the backend's DSL.
 */
interface Repository<T : Any> : Expression<List<T>>, Aliased {

    /**
     * The hooks a repository runs around save and delete, grouped by kind.
     *
     * Instances are immutable — [plus] returns a new set rather than mutating.
     */
    class Hooks<T : Any>(
        val onBeforeSave: List<OnBeforeSave<T>>,
        val onAfterSave: List<OnAfterSave<T>>,
        val onAfterDelete: List<OnAfterDelete<T>>,
    ) {
        companion object {
            /** Sorts the given [hooks] into their groups by type. */
            fun <T : Any> of(vararg hooks: Hook<T>) = of(hooks.toList())

            /** Sorts the given [hooks] into their groups by type. */
            fun <T : Any> of(hooks: List<Hook<T>>) = Hooks(
                onBeforeSave = hooks.filterIsInstance<OnBeforeSave<T>>(),
                onAfterSave = hooks.filterIsInstance<OnAfterSave<T>>(),
                onAfterDelete = hooks.filterIsInstance<OnAfterDelete<T>>(),
            )

            /** A hook set that does nothing. */
            fun <T : Any> empty() = Hooks<T>(
                onBeforeSave = emptyList(),
                onAfterSave = emptyList(),
                onAfterDelete = emptyList(),
            )
        }

        /** Marker for anything that can be registered on a repository. */
        interface Hook<T : Any>

        /** Transforms an entity on its way into the database, e.g. to stamp timestamps. */
        interface OnBeforeSave<T : Any> : Hook<T> {
            fun <X : T> onBeforeSave(repo: Repository<T>, storable: Storable<T>): Storable<X>
        }

        /** Reacts to an entity having been written. Cannot change what was stored. */
        interface OnAfterSave<T : Any> : Hook<T> {
            suspend fun <X : T> onAfterSave(repo: Repository<T>, stored: Stored<X>)
        }

        /** Reacts to an entity having been deleted. */
        interface OnAfterDelete<T : Any> : Hook<T> {
            suspend fun <X : T> onAfterDelete(repo: Repository<T>, deleted: Stored<X>)
        }

        /** Returns a new set with [hook] appended. */
        fun plus(hook: Hook<T>): Hooks<T> = plus(of(hook))

        /** Returns a new set with the hooks of [other] appended, group by group. */
        fun plus(other: Hooks<T>): Hooks<T> = Hooks(
            onBeforeSave = this.onBeforeSave.plus(other.onBeforeSave),
            onAfterSave = this.onAfterSave.plus(other.onAfterSave),
            onAfterDelete = this.onAfterDelete.plus(other.onAfterDelete),
        )

        /** Returns a new set with all given [hooks] appended. */
        fun plus(vararg hooks: List<Hook<T>>): Hooks<T> = plus(
            of(
                hooks.toList().flatten()
            )
        )

        /** Pipes [storable] through every before-save hook in order, each seeing the previous result. */
        fun <X : T> applyOnBeforeSaveHooks(repo: Repository<T>, storable: Storable<X>): Storable<X> {
            return onBeforeSave.fold(storable) { acc, hook -> hook.onBeforeSave(repo, acc) }
        }

        /**
         * Runs every after-save hook in order and returns [stored] unchanged.
         *
         * A failing hook does not stop the later ones. Afterwards a [VaultException] names the class of the first that
         * failed, the later failures suppressed in it; cancellation of the caller stops the remaining hooks.
         */
        suspend fun <X : T> applyOnAfterSaveHooks(repo: Repository<T>, stored: Stored<X>): Stored<X> {
            runEachContained(repo, "after-save", onAfterSave) { hook -> hook.onAfterSave(repo, stored) }

            return stored
        }

        /**
         * Runs every after-delete hook in order and returns [stored] unchanged.
         *
         * A failing hook does not stop the later ones. Afterwards a [VaultException] names the class of the first that
         * failed, the later failures suppressed in it; cancellation of the caller stops the remaining hooks.
         */
        suspend fun <X : T> applyOnAfterDeleteHooks(repo: Repository<T>, stored: Stored<X>): Stored<X> {
            runEachContained(repo, "after-delete", onAfterDelete) { hook -> hook.onAfterDelete(repo, stored) }

            return stored
        }

        /**
         * Runs [block] for each of [hooks], then throws a [VaultException] naming the class of the first hook that
         * failed, with the failures of later ones suppressed in it. Cancellation of the caller is rethrown at once and
         * stops the remaining hooks; a hook's own `CancellationException`, e.g. from its `withTimeout`, is a failure.
         */
        private suspend fun <H : Any> runEachContained(
            repo: Repository<T>,
            kind: String,
            hooks: List<H>,
            block: suspend (H) -> Unit,
        ) {
            var failure: VaultException? = null

            hooks.forEach { hook ->
                try {
                    block(hook)
                } catch (e: Throwable) {
                    if (e is CancellationException && !currentCoroutineContext().isActive) {
                        // A hook that failed before the cancellation still has to reach the log. Not added to e: other
                        // operations cancelled by the same parent share that instance. A fresh one per operation.
                        throw when (val first = failure) {
                            null -> e
                            else -> CancellationException(
                                "Cancelled after the $kind hooks of repository '${repo.name}' had failed"
                            ).apply {
                                initCause(e)
                                addSuppressed(first)
                            }
                        }
                    }

                    val wrapped = VaultException(
                        "The $kind hook ${hook::class.java.name} of repository '${repo.name}' failed", e
                    )

                    when (val first = failure) {
                        null -> failure = wrapped
                        else -> first.addSuppressed(wrapped)
                    }
                }
            }

            failure?.let { throw it }
        }
    }

    /**
     * The name of the repository
     */
    val name: String

    /**
     * The connection identifier of the repository
     */
    val connection: String

    /**
     * The type of the entities stored in the repository.
     *
     * This is needed for deserialization
     */
    val storedType: TypeRef<T>

    /**
     * Helper for accessing the repos this pointer
     */
    val repo: Repository<T> get() = this

    /**
     * Returns the expression type of the repo
     */
    override fun getType(): TypeRef<List<T>> = storedType.list

    /**
     * Gets the alias
     */
    override fun getAlias(): String {
        return name
    }

    /**
     * Ensures that the repository is set up properly
     *
     * Makes sure that:
     * 1. the repository is created in the database
     * 2. indexes are set up
     *
     * @see ensureRepository
     * @see ensureIndexes
     */
    suspend fun ensure() {
        ensureRepository()
        ensureIndexes()
    }

    /**
     * Ensures that the repository is created in the database
     */
    suspend fun ensureRepository() {}

    /**
     * Gets figures about the repository
     */
    suspend fun getStats(): VaultModels.RepositoryStats = VaultModels.RepositoryStats.empty

    /**
     * The hooks this repository runs, or null when the implementation does not expose them.
     *
     * Read by `Database.validateHooks`, which skips a repository that returns null.
     */
    fun getHooks(): Hooks<T>? = null

    /**
     * Validates that all indexes are set properly and that there are not excess indexes
     */
    suspend fun validateIndexes(): VaultModels.IndexesInfo = VaultModels.IndexesInfo.empty

    /**
     * Ensures that the indexes are set up
     */
    suspend fun ensureIndexes() {}

    /**
     * Drops all indexes and then re-creates them.
     */
    suspend fun recreateIndexes() {}

    /**
     * Returns a set of all entity classes that the repository stores.
     *
     * This includes the base type [storedType] and all of its registered polymorphic children,
     * transitively — grandchildren are included too. Abstract and sealed intermediates are left
     * out; [stores] still accepts those.
     */
    fun getAllStoredClasses(): Set<KClass<out T>> {
        @Suppress("UNCHECKED_CAST")
        val mainClass = storedType.type.classifier as KClass<out T>

        return listOf(mainClass)
            .plus(PolymorphicParentUtil.getChildren(mainClass))
            .toSet()
    }

    /**
     * Checks whether the repository stores the given [type].
     *
     * Matches the exact [storedType] or any subtype of it, transitively — so a grandchild in a
     * deeper polymorphic hierarchy matches, consistent with [getAllStoredClasses].
     *
     * When two repositories store overlapping hierarchies (one the parent, one a child), both
     * answer true for the child; `Database.getRepositoryStoringOrNull` then takes the first match
     * in registration order.
     */
    fun stores(type: KClassifier): Boolean {
        val storedClassifier = storedType.type.classifier

        // Is this the exact type that we store?
        if (type == storedClassifier) {
            return true
        }

        // Or is it a subtype of the type we store?
        val storedClass = storedClassifier as? KClass<*> ?: return false

        return (type as? KClass<*>)?.isSubclassOf(storedClass) == true
    }

    /**
     * Ensure that the given [idOrKey] is an ID in the form <NAME>/<KEY>
     */
    fun ensureId(idOrKey: String): String {
        return if (idOrKey.contains("/")) {
            idOrKey
        } else {
            "$name/$idOrKey"
        }
    }

    /**
     * The id the entity cache keys the document [id] by: spellings that always name the same document give one (Monko:
     * a 24-hex key all in lower or all in upper case). Null when [id] has no shared entry, so a Ref to it is looked up
     * each time (Monko: a mixed-case 24-hex key). Identity by default.
     */
    fun canonicalId(id: String): String? = id

    /**
     * Returns all documents in the repository.
     */
    suspend fun findAll(): Cursor<Stored<T>> = Cursor.empty()

    /**
     * Retrieves a document by id or key, or null if there is none.
     *
     * An id of another collection (`"other/key"`) or with more than one slash finds nothing, on every backend (see
     * [keyIn]).
     */
    suspend fun findById(id: String?): Stored<T>?

    /**
     * Inserts the given object into the database and returns the saved version
     */
    suspend fun <X : T> insert(new: X): Stored<X> = insert(New(new))

    /**
     * Inserts the given object into the database and returns the saved version
     */
    suspend fun <X : T> insert(new: X, modify: suspend (X) -> X): Stored<X> = insert(New(modify(new)))

    /**
     * Inserts the given object with the given key into the database and returns the saved version.
     *
     * [key] may be an id of this repository; an id of another collection, or with more than one slash, throws
     * [IllegalArgumentException] (see [requireKeyIn]).
     */
    suspend fun <X : T> insert(key: String?, new: X): Stored<X> = when (key) {
        null -> insert(new)
        else -> insert(New(_key = key.requireKeyIn(name), _value = new))
    }

    /**
     * Inserts the given object into the database and returns the saved version.
     *
     * A `_key` with a slash, or an `_id` of another collection, throws [IllegalArgumentException] (see
     * [requireValidIds]).
     */
    suspend fun <X : T> insert(new: New<X>): Stored<X>

    /**
     * Tries to insert the given [entry], returning null instead of throwing on failure.
     *
     * Swallows every [Throwable], including `CancellationException` — do not call this from a
     * coroutine that relies on cancellation propagating.
     */
    suspend fun <X : T> tryInsert(entry: X): Stored<X>? {
        return try {
            insert(entry)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Updates the given obj in the database and returns the saved version.
     *
     * Its `_id` must be exactly `"<name>/<_key>"`, else [IllegalArgumentException] (see [requireValidIds]). The `_key`
     * is used verbatim: legacy Monko documents with a slash in it can be saved through the [Stored] that was read.
     */
    suspend fun <X : T> save(stored: Stored<X>): Stored<X>

    /**
     * Saves the given storable and returns the saved version
     */
    suspend fun <X : T> save(storable: Storable<X>): Stored<X> = when (storable) {
        is New<X> -> insert(storable)

        is Stored<X> -> save(storable)

        is Ref<X> -> save(Stored(storable.resolve(), storable._id, storable._key, storable._rev))
    }

    /**
     * Save the given [storable] and applying the given [modify] before storing it.
     *
     * Returns the saved version
     */
    suspend fun <IN : T, OUT : T> save(storable: Storable<IN>, modify: suspend (IN) -> OUT): Stored<OUT> {
        val modified: Storable<OUT> = (storable as Storable<T>).withValue(
            modify(storable.resolve())
        )

        return save(modified)
    }

    /**
     * Applies [modify] to [stored] and writes it only if the value actually changed.
     *
     * Returns the saved version, or [stored] as-is when [modify] was a no-op. A [New] is always inserted: it has
     * never been written. Change detection is `equals`, so it only works for values with proper equality — data
     * classes.
     */
    suspend fun <X : T> saveIfModified(stored: Storable<X>, modify: suspend (X) -> X): Stored<X> {

        val originalValue = stored.resolve()
        val modifiedValue = modify(originalValue)

        return when (stored is New<X> || originalValue != modifiedValue) {
            true -> save(stored.withValue(modifiedValue))
            else -> stored.asStored
        }
    }

    /**
     * Removes the given entity.
     *
     * Its `_id` must be exactly `"<name>/<_key>"`, else [IllegalArgumentException] (see [requireValidIds]).
     */
    suspend fun <X : T> remove(entity: Stored<X>): RemoveResult = remove(entity.requireValidIds(name)._id)

    /**
     * Remove the document with the given id or key.
     *
     * An id of another collection removes nothing (count 0); one with more than one slash throws
     * [IllegalArgumentException] (see [keyInForRemove]).
     */
    suspend fun remove(idOrKey: String): RemoveResult

    /**
     * Remove all entries from the collection
     */
    suspend fun removeAll(): RemoveResult
}
