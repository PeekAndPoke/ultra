@file:Suppress("FunctionName")

package io.peekandpoke.karango.aql

import io.peekandpoke.karango.vault.KarangoRepository
import io.peekandpoke.karango.vault.requireArangoIds
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.lang.VaultDslMarker

@Suppress("unused", "UnusedReceiverParameter")
fun <T : Any> AqlStatementBuilder.INSERT(what: AqlExpression<T>) = AqlInsertExpression(what)

@JvmName("INSERT_Storable")
@Suppress("UNCHECKED_CAST")
fun <T : Any> AqlStatementBuilder.INSERT(what: AqlExpression<Storable<T>>) = INSERT(what as AqlExpression<T>)

@VaultDslMarker
class AqlInsertExpression<T : Any> internal constructor(private val what: AqlExpression<T>) {
    @Suppress("UNCHECKED_CAST")
    infix fun INTO(repo: KarangoRepository<in T>): AqlTerminalExpr<T> =
        AqlInsertExpressionInto(expression = what, repo = repo as KarangoRepository<T>)
}

internal class AqlInsertExpressionInto<T : Any>(
    private val expression: AqlExpression<T>,
    private val repo: KarangoRepository<T>,
) : AqlTerminalExpr<T> {

    override fun innerType() = expression.getType()

    override fun getType() = repo.getType()

    override fun print(p: AqlPrinter) {
        p.append("INSERT ").append(expression).append(" INTO ").append(repo).appendLine()
        p.append("RETURN NEW").appendLine()
    }
}

@Suppress("unused", "UnusedReceiverParameter")
fun <T : Any> AqlStatementBuilder.INSERT(entity: Storable<T>) = AqlInsertNewStorable(entity)

class AqlInsertNewStorable<T> internal constructor(val entity: Storable<T>)

/**
 * Inserts the entity into [repo]. A `_key` with a slash, an `_id` of another collection, and a stored entity that is
 * not one of [repo] or has no key, throw [IllegalArgumentException] when the query is built (ULTRA-00111).
 */
infix fun <T : Any, X : T> AqlInsertNewStorable<X>.INTO(repo: KarangoRepository<T>): AqlTerminalExpr<T> =
    AqlInsertNewStorableInto(entity.requireArangoIds(repo.name), repo)

internal class AqlInsertNewStorableInto<T : Any, X : T>(
    private val new: Storable<X>,
    private val repo: KarangoRepository<T>,
) : AqlTerminalExpr<T> {

    override fun innerType(): TypeRef<T> = repo.storedType

    override fun getType() = repo.getType()

    override fun print(p: AqlPrinter) {
        p.append("INSERT ").value("v", new).append(" INTO ").append(repo).appendLine()
        p.append("RETURN NEW").appendLine()
    }
}
