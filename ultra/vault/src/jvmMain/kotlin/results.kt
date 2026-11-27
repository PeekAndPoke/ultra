package io.peekandpoke.ultra.vault

/**
 * Represents the outcome of a document removal operation.
 *
 * There is no success flag: a [count] of 0 says only that nothing was removed. On Karango and Monko that means no
 * document matched; they throw other removal errors, and Karango's bulk `remove(entities)` skips a document it cannot
 * remove. A repository that does not implement removal returns [empty].
 *
 * @property count the number of documents actually removed, not the number attempted.
 * @property query the [TypedQuery] that was used for the removal, or `null` if the driver removes
 *   through its own API instead of a query.
 */
data class RemoveResult(val count: Long, val query: TypedQuery<*>?) {
    companion object {
        /** Nothing was removed; also the stand-in returned by repositories that do not implement removal. */
        val empty = RemoveResult(count = 0, query = null)
    }
}
