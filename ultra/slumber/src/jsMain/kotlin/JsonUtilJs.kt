package io.peekandpoke.ultra.slumber

/** JS has no exact big integer here, so such a number is refused rather than rounded. */
internal actual fun bigIntegerOrNull(text: String): Any? = null
