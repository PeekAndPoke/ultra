package io.peekandpoke.funktor.auth

import com.mongodb.client.model.Filters
import io.kotest.matchers.shouldBe
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import kotlinx.coroutines.flow.firstOrNull
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Date

class SessionStoreVaultMonkoSpec : SessionStoreVaultBaseSpec() {

    override fun KontainerBuilder.configureKontainer() {
        monko(MongoDbConfig.forUnitTests)
    }

    override fun FunktorAuthBuilder.configureAuth() {
        useMonko()
    }

    override suspend fun Kontainer.checkTtlCopy(id: String, expiresAt: Long) {
        val key = id.substringAfter("/")
        val bsonId: Any = if (ObjectId.isValid(key)) ObjectId(key) else key
        val doc = get(MonkoDriver::class).database.getCollection<Document>("system_auth_records")
            .find(Filters.eq("_id", bsonId)).firstOrNull()

        // The TTL index covers the Date copy: it must move with expiresAt, or Mongo deletes the session too early
        (doc?.get("_ttl") as? Date)?.time shouldBe expiresAt * 1000
    }

    override suspend fun Kontainer.insertRaw(doc: Map<String, Any?>) {
        get(MonkoDriver::class).database.getCollection<Document>("system_auth_records").insertOne(Document(doc))
    }
}
