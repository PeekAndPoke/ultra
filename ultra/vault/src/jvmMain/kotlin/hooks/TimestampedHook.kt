package io.peekandpoke.ultra.vault.hooks

import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable

/**
 * Stamps [Timestamped] entities with the current time on their way into the database.
 *
 * On insert both `createdAt` and `updatedAt` become 'now'. On update only `updatedAt` moves — as
 * long as the saved value still carries the stored `createdAt`, see [Timestamped.withTimestamps].
 * 'Now' comes from the injected [Kronos], so a test can pin it with `Kronos.fixed(...)`.
 *
 * Nothing applies this globally: hand [onBeforeSave] to the `Repository.Hooks` of every repository
 * that should be stamped.
 */
class TimestampedHook(
    private val kronos: Lazy<Kronos>,
) {
    companion object {
        /** Pairs [Timestamped] with this hook for `Database.validateHooks`. */
        val markerPair = HookMarkerPair(marker = Timestamped::class, hookName = "TimestampedHook") {
            it is OnBeforeSave<*>
        }
    }

    private class OnBeforeSave<T : Timestamped>(kronos: Lazy<Kronos>) : Repository.Hooks.OnBeforeSave<T> {

        private val kronos: Kronos by kronos

        override fun <X : T> onBeforeSave(repo: Repository<T>, storable: Storable<T>): Storable<X> {
            val value = storable.valueInternal
            val stamped = value.withTimestamps(kronos.instantNow())

            // X is chosen by the caller and erased at runtime, so the cast below cannot fail here: a value of
            // another class would only fail later, far from its cause.
            check(value::class.java.isInstance(stamped)) {
                "${value::class.java.name}.withTimestamps() returned a ${stamped::class.java.name}; " +
                        "it must return the receiver's own class"
            }

            @Suppress("UNCHECKED_CAST")
            return storable.withValue(stamped as X)
        }
    }

    /** Creates a before-save hook for a repository storing entities of type [T]. */
    fun <T : Timestamped> onBeforeSave(): Repository.Hooks.OnBeforeSave<T> = OnBeforeSave(kronos)
}
