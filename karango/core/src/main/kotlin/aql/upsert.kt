@file:Suppress("FunctionName")

package io.peekandpoke.karango.aql

import io.peekandpoke.karango.vault.KarangoRepository
import io.peekandpoke.karango.vault.requireArangoIds
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.vault.Storable

/**
 * Inserts or updates a document.
 */
@Suppress("unused", "UnusedReceiverParameter")
fun <T> AqlStatementBuilder.UPSERT(entity: Storable<T>, mode: AqlUpsertMode = AqlUpsertMode.Update) =
    AqlUpsertPartial(entity, mode)

/**
 * Inserts or updates a document by using the UPDATE variant.
 *
 * See https://www.arangodb.com/docs/stable/aql/operations-upsert.html
 */
@Suppress("unused")
fun <T : Any> AqlStatementBuilder.UPSERT_UPDATE(entity: Storable<T>) = UPSERT(entity, AqlUpsertMode.Update)

/**
 * Inserts or updates a document by using the "REPLACE" variant.
 *
 * See https://www.arangodb.com/docs/stable/aql/operations-upsert.html
 */
@Suppress("unused")
fun <T : Any> AqlStatementBuilder.UPSERT_REPLACE(entity: Storable<T>) = UPSERT(entity, AqlUpsertMode.Replace)

/**
 * The mode to used for updating documents.
 *
 * See https://www.arangodb.com/docs/stable/aql/operations-upsert.html
 */
enum class AqlUpsertMode {
    Update,
    Replace
}

class AqlUpsertPartial<T> internal constructor(
    val entity: Storable<T>,
    internal val mode: AqlUpsertMode,
)

/**
 * Upserts the entity into [repo]. A `_key` with a slash, an `_id` of another collection, and a stored entity that is
 * not one of [repo] or has no key, throw [IllegalArgumentException] when the query is built (ULTRA-00111).
 */
infix fun <T : Any, X : T> AqlUpsertPartial<X>.INTO(repo: KarangoRepository<T>): AqlTerminalExpr<T> =
    AqlUpsertIntoExpr(entity = entity.requireArangoIds(repo.name), repo = repo, mode = mode)

internal class AqlUpsertIntoExpr<T : Any, X : T>(
    private val entity: Storable<X>,
    private val repo: KarangoRepository<T>,
    private val mode: AqlUpsertMode,
) : AqlTerminalExpr<T> {

    override fun innerType(): TypeRef<T> = repo.storedType

    override fun getType() = repo.getType()

    override fun print(p: AqlPrinter) {
        p.append("UPSERT { _key: ").value("upsert_key", entity._key).append(" }").appendLine()

        p.indent {
            append("INSERT ").value("v", entity).appendLine()
            append("${mode.name.uppercase()} ").value("v", entity).append(" IN ").append(repo).appendLine()
            append("RETURN NEW").appendLine()
        }
    }
}
