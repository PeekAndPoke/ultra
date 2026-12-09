package io.peekandpoke.ultra.slumber

import java.math.BigInteger

/** The JVM keeps an integer beyond the Long range exact (ULTRA-00340 decision 5). */
internal actual fun bigIntegerOrNull(text: String): Any? = BigInteger(text)
