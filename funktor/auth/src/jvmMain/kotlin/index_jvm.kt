package io.peekandpoke.funktor.auth

import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.RoutingContext
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.cli.AuthGenerateJwtSigningSecretCliCommand
import io.peekandpoke.funktor.auth.db.karango.KarangoAuthRecordsRepo
import io.peekandpoke.funktor.auth.db.monko.MonkoAuthRecordsRepo
import io.peekandpoke.funktor.auth.emails.AuthMailPerformer
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.emails.AuthMailQueueStartCheck
import io.peekandpoke.funktor.auth.emails.AuthMailSender
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.auth.provider.GithubSsoAuth
import io.peekandpoke.funktor.auth.provider.GoogleSsoAuth
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.KontainerAware
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.module
import io.peekandpoke.ultra.vault.hooks.TimestampedHook

/** Helper for importing [FunktorAuth] into a [KontainerBuilder] */
fun KontainerBuilder.funktorAuth(
    builder: FunktorAuthBuilder.() -> Unit = {},
) = module(FunktorAuth, builder)

inline val KontainerAware.funktorAuth: AuthSystem get() = kontainer.get()
inline val ApplicationCall.funktorAuth: AuthSystem get() = kontainer.funktorAuth
inline val RoutingContext.funktorAuth: AuthSystem get() = call.funktorAuth

val FunktorAuth = module { builder: FunktorAuthBuilder.() -> Unit ->
    // Facade
    dynamic(AuthSystem::class)
    dynamic(AuthSystemAppHooks::class)

    // Auth mails go through background jobs, off the request path (ULTRA-00391)
    dynamic(AuthMailQueue::class) { AuthMailQueue.Unconfigured }
    dynamic(AuthMailPerformer::class, AuthMailSender::class)
    dynamic(AuthMailQueueStartCheck::class)
    dynamic(AuthSystem.Deps::class, AuthSystem.DefaultDeps::class)
    dynamic(AuthSystem.Storage::class)
    // Services
    instance(AuthRandom.default)
    // Provider Factories
    dynamic(EmailAndPasswordAuth.Factory::class)
    dynamic(GoogleSsoAuth.Factory::class)
    dynamic(GithubSsoAuth.Factory::class)
    // Storage
    dynamic(AuthRecordStorage::class)
    dynamic(AuthRecordStorage.Adapter::class) { AuthRecordStorage.Adapter.Null }
    // Sessions: unconfigured (the app does not start) until a backend is selected or withoutSessions() is called
    dynamic(SessionStore::class) { SessionStore.Unconfigured }
    // Shared by all requests: no dependencies, see SessionCache
    singleton(SessionCache::class) { SessionCache() }
    // The per-request session check of jwtCaller
    dynamic(JwtSessionCheck::class, AuthJwtSessionCheck::class)
    // Permission changes (e.g. saas memberships) make the user's tokens stale
    dynamic(PermissionsChangedListener::class, AuthPermissionsChangedListener::class)
    // API
    singleton(AuthApiFeature::class)
    // CLI
    singleton(AuthGenerateJwtSigningSecretCliCommand::class)

    FunktorAuthBuilder(this).apply(builder)
}

class FunktorAuthBuilder internal constructor(private val kontainer: KontainerBuilder) {

    companion object {
        const val DEFAULT_AUTH_RECORDS_REPO_NAME = "system_auth_records"
    }

    private var sessionsOff = false

    /**
     * Switches revocable sessions off: no session rows, tokens without session claims, no per-request check, and
     * refresh on the token alone. For tests and apps that opt out; a revoked or stolen token then lives until it
     * expires.
     */
    fun withoutSessions() {
        sessionsOff = true
        kontainer.dynamic(SessionStore::class) { SessionStore.Null }
    }

    private fun useVaultSessions() {
        if (sessionsOff) return

        kontainer.dynamic(SessionStore::class) { storage: AuthRecordStorage, random: AuthRandom, kronos: Kronos ->
            SessionStore.Vault(storage = storage, random = random, kronos = kronos)
        }
    }

    fun useKarango(
        authRecordsRepoName: String = DEFAULT_AUTH_RECORDS_REPO_NAME,
    ) {
        with(kontainer) {
            dynamic(AuthRecordStorage.Adapter::class, AuthRecordStorage.Adapter.Vault::class)

            dynamic(KarangoAuthRecordsRepo::class) {
                    driver: KarangoDriver,
                    onAfterSaves: List<AuthRecordStorage.OnAfterSave>,
                    timestamped: TimestampedHook,
                ->
                KarangoAuthRecordsRepo(
                    name = authRecordsRepoName,
                    driver = driver,
                    onAfterSaves = onAfterSaves,
                    timestamped = timestamped,
                )
            }

            dynamic(KarangoAuthRecordsRepo.Fixtures::class)
        }

        useVaultSessions()
    }

    fun useMonko(
        authRecordsRepoName: String = DEFAULT_AUTH_RECORDS_REPO_NAME,
    ) {
        with(kontainer) {
            dynamic(AuthRecordStorage.Adapter::class, AuthRecordStorage.Adapter.Vault::class)

            dynamic(MonkoAuthRecordsRepo::class) {
                    driver: MonkoDriver,
                    onAfterSaves: List<AuthRecordStorage.OnAfterSave>,
                    timestamped: TimestampedHook,
                ->
                MonkoAuthRecordsRepo(
                    name = authRecordsRepoName,
                    driver = driver,
                    onAfterSaves = onAfterSaves,
                    timestamped = timestamped,
                )
            }

            dynamic(MonkoAuthRecordsRepo.Fixtures::class)
        }

        useVaultSessions()
    }
}
