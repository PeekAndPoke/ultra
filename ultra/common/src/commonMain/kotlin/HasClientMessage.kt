package io.peekandpoke.ultra.common

/**
 * Marks an exception whose [clientMessage] may be shown to any caller, anonymous ones included.
 *
 * An error answer shows an exception's own text only through this marker: `Throwable.message` is never shown. The
 * [clientMessage] must carry no internals (queries, paths, hosts, class names) and no echo of the caller's input.
 */
interface HasClientMessage {
    /** The text a client may see. */
    val clientMessage: String
}
