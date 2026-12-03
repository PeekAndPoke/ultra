package io.peekandpoke.funktor.saas.storage

import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.ultra.security.user.UserId
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long one listener may take: the storages call them not cancellable, so a hung database would otherwise hold the
 * write for ever. Past it the listener fails as an ordinary error. Fixed, not configurable: a bump that needs longer
 * (very many members on a slow database) fails part-way, and is repaired with `authSystem.permissionsChanged(null,
 * memberIds)`.
 */
internal val PERMISSIONS_CHANGED_TIMEOUT: Duration = 30.seconds

/**
 * Tells every listener about the [userIds], each within [timeout]; one failing listener does not keep the others from
 * hearing, and the first failure is thrown at the end.
 */
internal suspend fun List<PermissionsChangedListener>.notifyAll(
    userIds: Set<UserId>,
    timeout: Duration = PERMISSIONS_CHANGED_TIMEOUT,
) {
    if (userIds.isEmpty()) return

    var failure: Throwable? = null

    forEach { listener ->
        try {
            withTimeoutOrNull(timeout) { listener.permissionsChanged(userIds) }
                ?: error("A permissions-changed listener did not finish within $timeout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (failure == null) failure = e else failure?.addSuppressed(e)
        }
    }

    failure?.let { throw it }
}
