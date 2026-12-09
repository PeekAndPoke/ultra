package io.peekandpoke.funktor.messaging

import com.arangodb.model.DocumentUpdateOptions
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import kotlinx.coroutines.future.await

class SentMessagesStorageKarangoSpec : SentMessagesStorageBaseSpec() {

    override fun KontainerBuilder.configureKontainer() {
        karango(ArangoDbConfig.forUnitTests)
    }

    override fun FunktorMessagingBuilder.configureMessaging() {
        useKarango()
    }

    override suspend fun Kontainer.stripSourceName(key: String) {
        // keepNull = false: a null value REMOVES the attribute; nested objects are merged, so only this one goes
        get(KarangoDriver::class).arangoDb.collection("system_sent_messages")
            .updateDocument(key, mapOf("content" to mapOf("sourceName" to null)), DocumentUpdateOptions().keepNull(false))
            .await().key shouldBe key
    }
}
