@file:Suppress("FunctionName")

package io.peekandpoke.karango.aql

import io.peekandpoke.karango.vault.KarangoRepository
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.lang.VaultDslMarker
import io.peekandpoke.ultra.vault.requireKeyIn

@Suppress("unused")
fun REMOVE(what: String): AqlRemovePreStage<String> = REMOVE(what.aql)

@Suppress("unused")
fun <E> REMOVE(what: AqlExpression<E>): AqlRemovePreStage<E> = AqlRemovePreStage(what)

/**
 * Removes [entity] by its key. `IN` a repository other than the one its `_id` names throws [IllegalArgumentException]
 * when the query is built (ULTRA-00111).
 */
@Suppress("unused")
fun <T> REMOVE(entity: Stored<T>): AqlRemovePreStage<String> =
    AqlRemovePreStage { repo -> entity._id.requireKeyIn(repo.name).aql }

@VaultDslMarker
class AqlRemovePreStage<E> internal constructor(
    /** The removed expression; it may depend on the repository it is removed `IN`. */
    private val expressionFor: (repo: KarangoRepository<*>) -> AqlExpression<E>,
) {
    internal constructor(what: AqlExpression<E>) : this({ _ -> what })

    infix fun <T : Any> IN(repo: KarangoRepository<T>): AqlTerminalExpr<T> =
        IN(repo = repo, options = {})

    fun <T : Any> IN(repo: KarangoRepository<T>, options: AqlRemoveOptions.() -> Unit): AqlTerminalExpr<T> =
        AqlRemoveIn(repo = repo, expression = expressionFor(repo), options = AqlRemoveOptions().apply(options))
}

class AqlRemoveOptions internal constructor() {
    var ignoreErrors: Boolean? = null
    var waitForSync: Boolean? = null
    var ignoreRevs: Boolean? = null

    fun getParams(): List<Pair<String, Boolean>> = listOfNotNull(
        ignoreErrors?.let { "ignoreErrors" to it },
        waitForSync?.let { "waitForSync" to it },
        ignoreRevs?.let { "ignoreRevs" to it },
    )
}

internal class AqlRemoveIn<E, T : Any> internal constructor(
    private val repo: KarangoRepository<T>,
    private val expression: AqlExpression<E>,
    private val options: AqlRemoveOptions,
) : AqlTerminalExpr<T> {

    override fun innerType(): TypeRef<T> = repo.storedType

    override fun getType() = repo.getType()

    override fun print(p: AqlPrinter) {
        p.append("REMOVE ").append(expression).append(" IN ").append(repo)

        options.getParams().takeIf { it.isNotEmpty() }?.let { params ->
            p.append(" OPTIONS { ")
            p.append(params.joinToString(", ") { (name, value) -> "$name: $value" })
            p.append(" } ")
        }

        p.nl()

        p.append("RETURN OLD")
        p.appendLine()
    }
}
