package io.peekandpoke.funktor.core.lifecycle

import org.slf4j.Logger

/**
 * Collects what the start-up checks find, so an operator sees every problem of a start at once (ULTRA-00379).
 *
 * A check is a kontainer [AppLifeCycleHooks.OnAppStarting] hook at [AppLifeCycleHooks.ExecutionOrder.StartChecks]; it
 * reports with [error] or [warning]. Every check runs, and a check that throws is a finding too, so it needs no
 * try/catch. Once an error exists, no hook below `StartChecks` runs any more. Then the lifecycle stops the start with
 * one [AppStartException] listing every error, and logs the warnings once, before any server, worker or
 * [AppLifeCycleHooks.OnAppStarted] hook. `lifeCycle { }` handlers run after this gate.
 *
 * Messages name things (repositories, realms, classes, config keys), never stored values. A kontainer singleton, for
 * one start per instance: nothing resets it.
 */
class AppStartFindings {

    /** One finding: the check that reported it, and what it found. */
    data class Finding(val source: String, val message: String)

    private val lock = Any()
    private val errorList = mutableListOf<Finding>()
    private val warningList = mutableListOf<Finding>()

    /** The errors reported so far. */
    val errors: List<Finding> get() = synchronized(lock) { errorList.toList() }

    /** The warnings reported so far. */
    val warnings: List<Finding> get() = synchronized(lock) { warningList.toList() }

    /** Reports a problem that stops the start. */
    fun error(source: String, message: String) {
        synchronized(lock) { errorList.add(Finding(source, message)) }
    }

    /** Reports a problem that is logged, but does not stop the start. */
    fun warning(source: String, message: String) {
        synchronized(lock) { warningList.add(Finding(source, message)) }
    }

    /** True when an error was reported so far. */
    fun hasErrors(): Boolean = synchronized(lock) { errorList.isNotEmpty() }

    /** Logs the warnings once to [log], then throws one [AppStartException] listing every error, if there is one. */
    internal fun gate(log: Logger, cause: Throwable? = null) {
        val warnings = warnings
        val errors = errors

        if (warnings.isNotEmpty()) {
            log.warn("App start: ${warnings.size} warning(s):\n" + warnings.joinToString("\n") { it.render() })
        }

        if (errors.isEmpty()) return

        throw AppStartException(
            "The app cannot start, ${errors.size} error(s) found at start:\n" +
                    errors.joinToString("\n") { it.render() },
            cause,
        )
    }

    /** `  - [source] message`, continuation lines indented under the text. */
    private fun Finding.render(): String =
        "[$source] $message".split("\n").mapIndexed { index, line ->
            if (index == 0) "  - $line" else "    $line"
        }.joinToString("\n")
}
