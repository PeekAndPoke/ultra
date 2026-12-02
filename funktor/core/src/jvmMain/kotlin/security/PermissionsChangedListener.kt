package io.peekandpoke.funktor.core.security

import io.peekandpoke.ultra.security.user.UserId

/**
 * Told when the permissions of a user changed, e.g. by funktor saas when a membership is added, removed or changed.
 * Funktor auth registers one: the user's live tokens become stale and their clients refresh. Lets a module report a
 * permission change without depending on the module that acts on it.
 */
fun interface PermissionsChangedListener {
    /** The permissions of the [userIds] changed. */
    suspend fun permissionsChanged(userIds: Set<UserId>)
}
