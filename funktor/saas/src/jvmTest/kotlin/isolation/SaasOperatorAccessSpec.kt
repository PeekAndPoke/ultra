package io.peekandpoke.funktor.saas.isolation

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.saas.funktorSaas
import io.peekandpoke.ultra.kontainer.kontainer

class SaasOperatorAccessSpec : StringSpec({

    "operatorAccess twice with different user types fails (ULTRA-00044)" {
        val e = shouldThrow<IllegalStateException> {
            kontainer {
                funktorSaas {
                    operatorAccess(userType = "OperatorUser")
                    operatorAccess(userType = "AppUser")
                }
            }
        }

        e.message shouldBe "operatorAccess(userType = 'AppUser'): already called with userType 'OperatorUser'; " +
                "an app has one operator user type"
    }

    "operatorAccess twice with the same user type is fine" {
        kontainer {
            funktorSaas {
                operatorAccess(userType = "OperatorUser")
                operatorAccess(userType = "OperatorUser")
            }
        }
    }

    "a blank operator user type is refused" {
        shouldThrow<IllegalArgumentException> { SaasOperatorAccess(userType = " ") }
    }
})
