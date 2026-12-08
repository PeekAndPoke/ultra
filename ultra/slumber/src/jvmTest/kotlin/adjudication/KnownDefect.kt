package io.peekandpoke.ultra.slumber.adjudication

import kotlin.reflect.KClass

/**
 * Asserts that the known defect [ids] is still present.
 *
 * [block] states the CORRECT behaviour. Today it must fail with one of [expected] (by default an
 * [AssertionError]); any other throwable propagates, so the spec cannot pass for the wrong reason. Once
 * [block] passes, the defect is fixed and this fails: remove the marker and keep the assertions.
 */
fun knownDefect(
    ids: String,
    vararg expected: KClass<out Throwable> = arrayOf(AssertionError::class),
    block: () -> Unit,
) {
    val failure = try {
        block()
        null
    } catch (e: Throwable) {
        if (expected.none { it.isInstance(e) }) throw e
        e
    }

    if (failure == null) {
        throw AssertionError("known defect $ids is fixed: remove the marker")
    }
}
