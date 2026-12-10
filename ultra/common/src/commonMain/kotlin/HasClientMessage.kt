package io.peekandpoke.ultra.common

/**
 * Marks an exception whose [clientMessage] may be shown to any caller, anonymous ones included.
 *
 * The funktor-rest status pages (the 400 and 500 answers) show an exception's own text only through this marker, never
 * `Throwable.message`. Answers a handler builds itself are its own business: the auth endpoints still echo messages
 * until ULTRA-00051. The [clientMessage] must carry no internals (queries, paths, hosts, fully qualified class names) and no echo of
 * the caller's input.
 */
interface HasClientMessage {
    /** The text a client may see. */
    val clientMessage: String
}
