package io.peekandpoke.funktor.saas.storage

import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.ultra.security.user.UserId
import kotlin.coroutines.cancellation.CancellationException

/**
 * Tells every listener about the [userIds]; one failing listener does not keep the others from hearing, and the first
 * failure is thrown at the end.
 */
internal suspend fun List<PermissionsChangedListener>.notifyAll(userIds: Set<UserId>) {
    if (userIds.isEmpty()) return

    var failure: Throwable? = null

    forEach { listener ->
        try {
            listener.permissionsChanged(userIds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (failure == null) failure = e else failure?.addSuppressed(e)
        }
    }

    failure?.let { throw it }
}
