package io.peekandpoke.funktor.auth.domain

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.security.user.UserId

/** ULTRA-00051 (maintainer, 2026-12-10, "Accept + seed activation"): an activated account keeps its schedule. */
class SignUpAttemptNoticeSpec : StringSpec({

    "the record seeded at activation continues the pending account's re-send schedule" {
        val createdAt = MpInstant.parse("2026-12-10T10:00:00Z")
        val lastSentAt = MpInstant.parse("2026-12-10T10:06:00Z")
        val marker = AuthRecord.PendingActivation(
            realm = RealmId("r"), ownerId = UserId("users/1"), createdAt = createdAt, resends = 1, lastSentAt = lastSentAt,
            claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO,
        )

        AuthRecord.SignUpAttemptNotice.continuing(marker) shouldBe AuthRecord.SignUpAttemptNotice(
            realm = RealmId("r"),
            ownerId = UserId("users/1"),
            createdAt = createdAt,
            resends = 1,
            lastSentAt = lastSentAt,
            // The first cycle: it started with the sign-up, and its delays index from 0, as the marker's do
            cycleStartedAt = null,
            cycleFirst = 0,
        )
    }
})
