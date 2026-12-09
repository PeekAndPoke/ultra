package io.peekandpoke.funktor.messaging

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import io.kotest.matchers.shouldBe
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import org.bson.Document
import org.bson.types.ObjectId

class SentMessagesStorageMonkoSpec : SentMessagesStorageBaseSpec() {

    override fun KontainerBuilder.configureKontainer() {
        monko(MongoDbConfig.forUnitTests)
    }

    override fun FunktorMessagingBuilder.configureMessaging() {
        useMonko()
    }

    override suspend fun Kontainer.stripSourceName(key: String) {
        val bsonId: Any = if (ObjectId.isValid(key)) ObjectId(key) else key
        get(MonkoDriver::class).database.getCollection<Document>("system_sent_messages")
            .updateOne(Filters.eq("_id", bsonId), Updates.unset("content.sourceName"))
            .modifiedCount shouldBe 1L
    }
}
