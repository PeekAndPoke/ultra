package io.peekandpoke.ultra.vault

/**
 * Represents the outcome of a document removal operation.
 *
 * There is no success flag: a [count] of 0 says only that nothing was removed, because no document matched or
 * (Karango) a concurrent write won. Karango and Monko throw other removal errors; Karango's bulk
 * `remove(entities)` skips a document it cannot remove.
 *
 * @property count the number of documents actually removed, not the number attempted.
 * @property query the [TypedQuery] that was used for the removal, or `null` if the driver removes
 *   through its own API instead of a query.
 */
data class RemoveResult(val count: Long, val query: TypedQuery<*>?) {
    companion object {
        /**
         * An empty result indicating no documents were removed.
         *
         * Also the stand-in returned by repositories that do not implement removal at all.
         */
        val empty = RemoveResult(count = 0, query = null)
    }
}
