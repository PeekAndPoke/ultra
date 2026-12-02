package io.peekandpoke.funktor.auth

import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import kotlinx.coroutines.future.await

class SessionStoreVaultKarangoSpec : SessionStoreVaultBaseSpec() {

    override fun KontainerBuilder.configureKontainer() {
        karango(ArangoDbConfig.forUnitTests)
    }

    override fun FunktorAuthBuilder.configureAuth() {
        useKarango()
    }

    override suspend fun Kontainer.insertRaw(doc: Map<String, Any?>) {
        get(KarangoDriver::class).arangoDb.collection("system_auth_records").insertDocument(doc).await()
    }
}
