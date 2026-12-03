package io.peekandpoke.ultra.security.jwt

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

class JwtAddClaimsSpec : StringSpec({

    fun key(id: String, secret: String = "add-claims-signing-key-rfc7518-requires-sixty-four-bytes-minimum!!") =
        JwtSigningKey(id = id, secret = Redacted(secret))

    fun config(vararg keys: JwtSigningKey) = JwtConfig(
        issuer = "iss",
        audience = "aud",
        keys = keys.toList(),
        permissionsNs = "permissions",
        userNs = "user",
    )

    val generator = JwtGenerator(config(key("k1")))

    fun mint(gen: JwtGenerator = generator) = gen.createJwt(
        user = JwtUserData(id = UserId("users/1"), desc = "d", type = "t", email = EmailAddress("a@example.com")),
        permissions = UserPermissions(org = OrgId("orgs/1"), roles = setOf("admin")),
    ) {
        withClaim("custom", "kept")
    }

    fun kidOf(token: String): String? = Json.parseToJsonElement(
        String(Base64.getUrlDecoder().decode(token.split('.')[0]))
    ).jsonObject["kid"]?.jsonPrimitive?.content

    "adds the claims and keeps every original claim unchanged" {
        val original = mint()
        val extended = generator.addClaims(
            original,
            mapOf("funktor:sid" to JsonPrimitive("abc"), "funktor:sv" to JsonPrimitive(3)),
        )

        val before = generator.verify(original)
        val after = generator.verify(extended)

        after.claims.filterKeys { it !in setOf("funktor:sid", "funktor:sv") } shouldBe before.claims
        after.getClaim("funktor:sid").asString() shouldBe "abc"
        after.claims["funktor:sv"] shouldBe JsonPrimitive(3)
        generator.extractUserData(after) shouldBe generator.extractUserData(before)
        generator.extractPermissions(after) shouldBe generator.extractPermissions(before)
    }

    "refuses to overwrite a claim the token already has" {
        val original = mint()

        shouldThrow<IllegalArgumentException> {
            generator.addClaims(original, mapOf("custom" to JsonPrimitive("replaced")))
        }

        shouldThrow<IllegalArgumentException> {
            generator.addClaims(original, mapOf("sub" to JsonPrimitive("users/2")))
        }
    }

    "refuses a token that does not verify" {
        val foreign = mint(JwtGenerator(config(key("other", "a-different-secret-that-is-at-least-sixty-four-bytes-long-ok!!!!!!"))))

        shouldThrow<JwtVerificationException> {
            generator.addClaims(foreign, mapOf("funktor:sid" to JsonPrimitive("abc")))
        }

        val tampered = mint().let { it.dropLast(2) + if (it.endsWith("AA")) "BB" else "AA" }

        shouldThrow<JwtVerificationException> {
            generator.addClaims(tampered, mapOf("funktor:sid" to JsonPrimitive("abc")))
        }
    }

    "signs with the current signing key, as createJwt does, after a rotation" {
        val old = key("k-old")
        val new = key("k-new", "the-new-signing-key-after-rotation-must-be-sixty-four-bytes-long!!")

        val beforeRotation = JwtGenerator(config(old))
        val afterRotation = JwtGenerator(config(new, old))

        val issuedUnderOld = mint(beforeRotation)
        kidOf(issuedUnderOld) shouldBe "k-old"

        val extended = afterRotation.addClaims(issuedUnderOld, mapOf("funktor:sid" to JsonPrimitive("abc")))

        kidOf(extended) shouldBe "k-new"
        kidOf(extended) shouldBe kidOf(mint(afterRotation))
        // Verifies once the old key is gone
        JwtGenerator(config(new)).verify(extended).getClaim("funktor:sid").asString() shouldBe "abc"
        (extended != issuedUnderOld) shouldBe true
    }
})
