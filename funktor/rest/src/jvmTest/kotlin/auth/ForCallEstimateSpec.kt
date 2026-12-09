package io.peekandpoke.funktor.rest.auth

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.ultra.remote.ApiAccessLevel
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.TypedApiEndpoint
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.security.user.User
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.security.user.UserRecord
import kotlinx.serialization.builtins.serializer

/**
 * ULTRA-00229: a `forCall` rule sees the request's arguments, so unless it says otherwise the access matrix reports
 * its route as [ApiAccessLevel.Partial], never as full access.
 */
class ForCallEstimateSpec : StringSpec({

    val endpoint = TypedApiEndpoint.Get(uri = "/things/{id}", response = Unit.serializer().api())

    val alice = AuthRule.EstimateCtx(
        user = User(record = UserRecord.LoggedIn(userId = UserId("alice")), permissions = UserPermissions()),
    )

    val superUser = AuthRule.EstimateCtx(
        user = User(
            record = UserRecord.LoggedIn(userId = UserId("root")),
            permissions = UserPermissions(isSuperUser = true),
        ),
    )

    val anonymous = AuthRule.EstimateCtx(user = User.anonymous)

    "AuthRule.forCall estimates Partial by default" {
        val rule = AuthRule.forCall<Unit, Unit>("owns the thing") { true }

        rule.estimate(alice) shouldBe ApiAccessLevel.Partial
        rule.estimate(superUser) shouldBe ApiAccessLevel.Partial
    }

    "an explicit estimateFn still decides" {
        AuthRule.forCall<Unit, Unit>("always", estimateFn = { ApiAccessLevel.Granted }) { true }
            .estimate(alice) shouldBe ApiAccessLevel.Granted

        AuthRule.forCall<Unit, Unit>("never", estimateFn = { ApiAccessLevel.Denied }) { false }
            .estimate(alice) shouldBe ApiAccessLevel.Denied
    }

    "an ownership route written with authorize { forCall } reads Partial behind an authenticated floor" {
        val group = object : ApiRoutes("things", authFloor = { authenticated() }) {
            val update = endpoint.mount {
                authorize { forCall("owns the thing") { true } }
                    .handle { ApiResponse.ok(Unit) }
            }
        }

        val route = group.all.single()

        route.estimateAccess(alice) shouldBe ApiAccessLevel.Partial
        // The floor still denies the anonymous caller
        route.estimateAccess(anonymous) shouldBe ApiAccessLevel.Denied
    }

    "a forCall inside forAny or forAll reads Partial too" {
        val anyGroup = object : ApiRoutes("things", authFloor = { authenticated() }) {
            val some = endpoint.mount {
                authorize { forAny { forRole("auditor"); forCall("owns the thing") { true } } }
                    .handle { ApiResponse.ok(Unit) }
            }
        }

        // Not an auditor: only the forCall arm can admit alice, and it depends on the arguments
        anyGroup.all.single().estimateAccess(alice) shouldBe ApiAccessLevel.Partial

        val allGroup = object : ApiRoutes("things", authFloor = { authenticated() }) {
            val every = endpoint.mount {
                authorize { forAll { forCall("owns the thing") { true } } }
                    .handle { ApiResponse.ok(Unit) }
            }
        }

        allGroup.all.single().estimateAccess(alice) shouldBe ApiAccessLevel.Partial
    }
})
