# ULTRA-00124: Messaging follow-ups from the email review gate

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
>
> **Part of:** ULTRA-00251 (Funktor framework epic)

**Source:** the 3-agent gate on ULTRA-00123 (framework composed email sender)
**Security-critical:** items 1 and 2 are; the rest are correctness or ergonomics.

Everything here was CONFIRMED against the code during the gate and deliberately not fixed in that
change, either because it is pre-existing and separable or because it belongs with account
activation. Ordered by value.

## 1. Boot-time warning when mail is silently not going anywhere

Three distinct configurations make mail vanish with no signal at all, and the sender reports
`success = true` in every one:

- **`environment = "test"` in production** — the module substitutes a capturing sender, so mail is
  now not merely discarded but RETAINED: up to 1000 full bodies, including live reset tokens, in a
  long-lived JVM heap with no TTL. One heap dump (an OOM artifact, a crash report shipped to an error
  tracker) yields them all.
- **`environment = "dev"` with no `devOverrides`** — `application.dev.conf` still does
  `include "dev.overrides.conf"`, a **gitignored** file. Without it `applyDevConfig` is a no-op and a
  local run mails real addresses from the shared database. This is the *same* gitignored-file
  dependency that caused the original incident, one environment over.
- **Production with no `useSender`** — falls back to `NullEmailSender`, which discards everything and
  reports success.

Per the standing rule that a check aborting or warning at boot must state the concrete FIX, not just
what is wrong. The messaging module knows all three at composition time.

## 2. Anonymization covers LINKS, not SECRETS — and only the body

`EmailStoring.withAnonymizedContent` is the control keeping live tokens out of `system_sent_messages`,
which the sent-messages inspector shows to support staff. It now strips hrefs and bare URLs
(case-insensitively, any scheme). It does NOT cover:

- **A token that is not a URL.** A 6-digit activation code or OTP printed as text is stored verbatim.
  This lands directly on the activation feature if it uses a code rather than a link.
- **A URL split across lines.** `bareUrlRegex` is whitespace-bounded, so a plain-text mail wrapped at
  72 columns leaves the token fragment behind as a bare word.
- **Anything outside `body`.** `StoringEmailHook` persists `subject`, `refs`, `tags` and attachments
  raw, never through `modifyContent`. Nothing leaks today (`AuthRealm` puts only `user._id` and the
  address into refs), but the policy offers no protection if a future mail puts a code in the subject
  or a token-bearing PDF in an attachment.

Suggested direction: an explicit `WithContent.redacting(secret)` taking the value the caller already
holds, rather than trying to pattern-match secrets. Rename or re-document so callers know the scope.

## 3. `senderName` never reaches the `From` header

`AuthRealm.DefaultMessaging` takes `senderName` and uses it ONLY in the body sign-off
(`AuthRealm.kt:89,127`). `Email.source` is the bare address, and both providers pass it through as
one (`AwsSesSender.kt:85,139`; `SendgridSender.kt:80`). Every auth mail from every realm arrives with
no display name — a measurable deliverability and trust penalty, and four realms configure a value
that does nothing.

Needs a first-class `Email.sourceName: String?` mapped per provider, NOT string concatenation: SES's
`.source()` accepts `"Name <addr>"` but SendGrid's `Email` takes name and address separately.

## 4. Sender identity is a code literal, and one of them is wrong

All four demo realms hardcode `"treore@jointhebase.co"` — a personal-looking address on a domain
unrelated to the app, duplicated 4×, with nothing tying it to the SES verified identity or DKIM
domain. Changing the sending domain, or having staging send from a different one, is a four-file code
change.

The narrow fix: `funktorMessaging` supplies a config-sourced DEFAULT source address, applied when
`Email.source` is blank; realms keep display name and application name and may override the address.
Do not centralise branding — a realm genuinely is a branding boundary.

**Constraint worth recording rather than fixing:** `AuthRealm.Messaging` is a realm-level `val` with
no org parameter, and password reset happens BEFORE org selection, so for an `OrgPolicy.Required`
realm the org is not known at send time. Per-org white-labelled sender identity is not expressible in
this shape at all. That is fine now; it is the thing that must change first when B2B2C wants
tenant-branded mail.

## 5. No `OnBeforeSend` hook — activation resend has nowhere to put a throttle

> **SUPERSEDED 2026-07-27 by ULTRA-00128 (signup mail throttle).** Same mechanism, but
> it now has a SHIPPED consumer as well as a hypothetical one: account activation made anonymous
> sign-up send mail to a caller-chosen address, with no throttle anywhere. Work it there.

`EmailHooks` has only `OnAfterSend`. There is no point in the chain at which a send can be
suppressed, so suppression lists, per-address throttling and send-idempotency cannot be expressed.
"Resend activation email" is a textbook mail-bombing vector — hit in a loop against a victim address
— and there is currently no place to put the defence. Needed BEFORE activation resend ships.

## 6. The provider layer has zero tests

`AwsSesSender` and `SendgridSender` have no test at all, and test mode now guarantees they are never
constructed — so the whole provider layer is unreachable from any test. `prepareWithAttachments` is
the only consumer of the `com.sun.mail:jakarta.mail` dependency; if a consumer excludes or downgrades
`jakarta.activation`, `javax.activation.DataHandler` throws `NoClassDefFoundError`, which
`catch (error: Throwable)` converts into a failed-but-successful-looking send.

A pure unit test over `prepareWithAttachments` (no SES client needed) asserting the MIME parts,
recipients and attachment would also pin the jakarta.mail contract the dependency comment argues for.

## 7. `funktor-demo` has no test that triggers a mail flow

Its own composed chain — the `config.devOverrides?.mailing` plumbing, the SES config path, the four
realm identities — is unverified end to end. The framework-level tests cover the composition; nothing
covers the demo's use of it.

## 8. Smaller, confirmed

- **An app can override `Mailing` itself** and lose the whole composition. The design doc's "THE
  composition site, and deliberately the only one" is true of everything except that. Either pin it
  with a test or document it as unsupported.
- **`MailingOverride.None`** has no callers (dead).
- **`RealmId` does not use `isForbiddenInId`**, though the relocated KDoc in `ultra:common` now claims
  every id type does. `RealmId` uses a stricter allowlist, so this is a doc inaccuracy, not a hole —
  and it is the concrete case behind the denylist-vs-allowlist question parked in
  ULTRA-00110 (value class ids migration) Step 5.

## Out of scope here, recorded elsewhere

- `LogCollector.Appender` (funktor:insights) has NO minimum level, and the insights GUI routes have no
  auth floor — so any DEBUG line is persisted to disk and served unauthenticated. The messaging change
  no longer feeds it mail bodies, but the underlying exposure is real and belongs to insights.
- `SentMessage.Lookup` folds recipient addresses into `refs`, and `findByRefs` is un-tenanted →
  recorded as a red-team scenario in ULTRA-00125 (redteam messaging).

## Maintainer decisions (2026-12-09)

- (1) 'Mail goes nowhere' is an ERROR at boot: production without a sender, dev without `devConfig` stop the start, each with a one-line opt-out; test mode logs one WARN.
- (2) `WithContent.redacting(secrets)` blanks given secrets in subject and body; refs, tags and attachments are documented as stored as given.
- (3) `Email.sourceName: String?`, mapped per provider, an additive stored field.
- (4) The demo sender address stays as it is and moves into demo config.
- Item 5 struck (superseded by ULTRA-00128).

## Maintainer decisions (2026-12-10)

- Round 2, `DEV_CONFIG_OUTSIDE_DEV` (second unclean round): "Skip QA, reword". No finding on qa environments; elsewhere
  outside dev and test the warning says what the dev config does (prefixed, redirected or discarded), that a redirect
  is intended on staging, and that production passes no devConfig.

## Implementation (2026-12-09, wt/kraft-msg)

The epic ULTRA-00251 has no "Maintainer decisions" section; the ones above are applied as written.

- **(1) Boot check.** `MessagingStartCheck` (funktor:messaging), a `StartChecks` hook reporting to `AppStartFindings`:
  - outside test and dev, no `useSender` call: ERROR `NO_SENDER`; opt-out `useSender { NullEmailSender() }` (no new API);
  - dev (`isLocalDev`) without a `MailingDevConfig`: ERROR `DEV_WITHOUT_DEV_CONFIG`; opt-out
    `funktorMessaging { allowDevWithoutDevConfig() }` (new builder method);
  - test: one WARN `TEST_MODE` (mail captured in memory, full bodies); logged once by the start gate.
  Every message names its fix. The module now needs `AppStartFindings` in the kontainer (funktorCore registers it;
  hand-built test kontainers must add `singleton(AppStartFindings::class)`).
- **(2) Redaction.** `EmailStoring.WithContent.redacting(vararg secrets)` / `redacting(Collection)`: each non-blank
  secret, raw, HTML-escaped and URL-encoded, becomes `#redacted` in the stored subject and body; composes with
  `anonymizeLinks()` in either order. KDoc of `EmailStoring` says refs, tags, attachments (and the subject under
  `WithoutContent`) are stored as given; `anonymizeLinks` / `withAnonymizedContent` say they cover links only.
- **(3) `Email.sourceName: String?`** (last parameter, default null). SES: simple request `Source` becomes
  `InternetAddress(source, name, UTF-8).toString()` (quoted, MIME-encoded when not ASCII); raw message `From` the same
  address object; no name means the address goes through unchanged as before. SendGrid: `Email(source, name)`.
  Stored: `SentMessageModel.Content.EmailContent.sourceName: String? = null`, written by `StoringEmailHook` for both
  policies. **The AuthRealm half is BLOCKED** (funktor/auth is outside this track): `DefaultMessaging` still sends
  `senderName` only in the sign-off. The fix there is one line, e.g. `built.copy(sourceName = senderName)` in
  `sendAuthEmail`, or `sourceName = senderName` in `authEmail(...)` of `AuthEmailTemplates.kt`.
- **(4) Demo sender address** unchanged, moved to demo config: `mailing.senderEmail` in `application.common.conf`,
  `FunktorDemoConfig.MailingConfig`; the four realms inject `FunktorDemoConfig` and read it.
- **(6) Provider tests.** `SendgridSender.prepare(email)` and `AwsSesSender.prepareWithoutAttachments` are now
  `internal` and tested (`SendgridSenderSpec`, `AwsSesMimeSpec`: recipients to/cc/bcc, body part, attachment, From).
  **Bug found and fixed:** SendGrid attachments were built as `Attachments.Builder(mimeType, base64)`, but the builder
  takes `(fileName, content)`: every attachment went out named like its MIME type and with no type. Now
  `Builder(filename, base64).withType(mimeType)`.
- **(7) Demo mail flow.** `MessagingDemoTest`: a password reset in each of the four realms is captured from the
  configured address, and the stored copy (tag `password-reset`) holds `#anonymized`, no reset link; the test-mode
  warning is reported. `MessagingDevWithoutOverridesTest`: the demo in dev without overrides does not start and names
  the fix. `MessagingDevWithOverridesTest`: with overrides it starts and `disableEmails` reaches the chain.
  **Bug found and fixed:** `dev.overrides.conf.tpl` said `devOverrides.messaging { ignoredDomains }`, which config
  loading ignores, so a developer who copied the template got no dev config at all. Now `mailing { ignoreDomains }`,
  pinned by a test that parses the template.
- **(8)** `Mailing` KDoc and the composition comment: registering an own `Mailing` is unsupported.
  `MailingOverride.None` removed. **RealmId KDoc item BLOCKED:** the inaccurate sentence ("Shared deliberately by
  every id type") is in `ultra/common/src/commonMain/kotlin/strings.kt`, outside this track.

### Test evidence

- `:funktor:messaging:jvmTest` 96 tests, 0 failures (XML). `:funktor-demo:server:test` 66 tests, 0 failures (XML).
- RED before the change: every new assertion was red with the change reverted, shown by the mutants below (each is a
  revert of one part). The SendGrid attachment and template tests are red on the old code as such.
- Mutants (cp backup, mutate, run, restore, cmp), messaging suite, 96 tests each:

| Mutant | Killed by |
|---|---|
| M1 SendGrid attachment builder args as before | SendgridSenderSpec (1) |
| M2 SES raw From ignores the name | AwsSesMimeSpec (1) |
| M3 SES simple Source ignores the name | AwsSesMimeSpec (2) |
| M4 SendGrid from ignores the name | SendgridSenderSpec (1) |
| M5 storing hook drops sourceName | FunktorMessagingBuilderSpec (1) |
| M6 `sourceName` without default | SURVIVED: equivalent, Slumber reads a missing nullable as null (the strip test is effective: T1, T2) |
| M7 redacting without the HTML-escaped form | EmailStoringSpec (1) |
| M8 redacting without the URL-encoded form | EmailStoringSpec (1) |
| M9 redacting keeps blank secrets | EmailStoringSpec (1) |
| M10 redacting drops the previous policy | EmailStoringSpec (1) |
| M11 `useSender` not recorded | MessagingStartCheckSpec (1) |
| M12 dev opt-out ignored | MessagingStartCheckSpec (1) |
| M13 no test-mode warning | MessagingStartCheckSpec (1) |
| M14 dev check off | MessagingStartCheckSpec (1) |
| M15 hook does not apply the policy to the subject | FunktorMessagingBuilderSpec (1) |
| T1 / T2 the raw strip in the old-record test is a no-op (Karango / Monko) | the storage spec of that backend (1 each) |

Demo suite (66 tests each): D1 start check not registered: killed by MessagingDevWithoutOverridesTest and
MessagingDemoTest (2); D2 template keys as before: MessagingDemoTest (1); D3 b2b realm ignores the config address:
MessagingDemoTest (1).

### Round-1 fix batch (2026-12-09)

- R1-1: `dev.overrides.conf.tpl` is safe by default (`disableEmails = true`, a commented `destination` line saying how
  to receive mail instead). `MessagingStartCheck` adds two WARN findings: `DEV_CONFIG_DELIVERS` (dev, a dev config
  that neither disables nor redirects to a valid address, the same `isEmail` rule as the redirect) and
  `DEV_CONFIG_OUTSIDE_DEV` (a dev config outside dev and test: mail there is prefixed, discarded or redirected).
- m-a: `DEV_WITHOUT_DEV_CONFIG` says "pass one that disables or redirects", names `MailingDevConfig(disableEmails =
  true)`; dev without a dev config AND without a sender reports `DEV_WITHOUT_DEV_CONFIG_NO_SENDER` (mail discarded).
- m-b: the debug log hook logs the subject through the mail's `WithContent.modifyContent`; under `WithoutContent` or
  no policy it logs `subject=(not logged)`.
- m-c: `Email` refuses a `sourceName` with control characters (`isISOControl`: CR, LF, NUL, C1) in `init`, with a
  clear message; `copy` goes through it too.
- m-d: `EmailStoring.withContent()` and `withAnonymizedContent()` return `WithContent` (the JVM signature changes;
  source compatible), so `.redacting(...)` chains without a cast.
- m-e: `MessagingDemoRealmMailTest` runs the four realm resets with a config copy whose sender is
  `realm-mail@funktor-demo.test`; `MessagingDemoTest` keeps the pin of the committed value.
- m-f: funktor/all `createBlueprint(config, withMailSender = true)` adds `useSender { NullEmailSender() }`;
  `StartCheckMessagingNoSenderE2eSpec` (in `StartChecksE2eSpec.kt`) starts in prod without one and asserts
  `[Messaging] NO_SENDER`. funktor/auth `DefaultMessaging.sendAuthEmail` sets `sourceName = senderName` unless the
  template set one (inside the try, so an invalid name degrades to a failed result); asserted end to end in
  `PasswordResetEmailE2eSpec` (`sourceName shouldBe "Test"`).
- Still open, later: the `isForbiddenInId` KDoc in `ultra/common/src/commonMain/kotlin/strings.kt` (RealmId).

Evidence of the fix batch (XML counts): `:funktor:messaging:jvmTest` 103/0, `:funktor-demo:server:test` 66/0,
`:funktor:auth:jvmTest` 444/0, `:funktor:all:jvmTest` 701/0.

- `:funktor:auth:jvmTest`: the first run had 1 failure in `AuthRealmActivationKarangoSpec` ("an activation that lost
  to the claim changes nothing", a retire race, no mail involved). The rerun was 444/0, so it looks flaky.
- `:funktor:all:jvmTest`: the first run collided with another `funktor:all` run in this worktree (results file
  deleted mid-run) and does not count. The second found the new e2e with 2 errors: the test config enables
  insights, so the prod start was also refused by Insights. The e2e now turns insights off, and the third run was 701/0.

Mutants (cp backup, mutate, run, restore, cmp):

| Mutant | Killed by |
|---|---|
| R1 no `DEV_CONFIG_DELIVERS` | MessagingStartCheckSpec (1) |
| R2 no `DEV_CONFIG_OUTSIDE_DEV` | MessagingStartCheckSpec (1) |
| R3 no-sender dev text not used | MessagingStartCheckSpec (1) |
| R4 log subject past the policy | FunktorMessagingBuilderSpec (1) |
| R5 raw subject logged without a content policy | FunktorMessagingBuilderSpec (1) |
| R6 `sourceName` not validated | AwsSesMimeSpec, SendgridSenderSpec (2) |
| D3 b2b realm uses the literal address again | MessagingDemoRealmMailTest (1) |
| D4 template delivers (`disableEmails = false`) | MessagingDemoTest (1) |
| A1 `sendAuthEmail` drops `senderName`, A2 blueprint always has a sender (one combined run) | PasswordResetEmailE2eSpec (1), StartCheckMessagingNoSenderE2eSpec (1) |

### Review ledger

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `funktor-demo/server/src/main/resources/config/dev.overrides.conf.tpl` | The template (`disableEmails = false`, `destination = ""`) parses into a dev config that passes `DEV_WITHOUT_DEV_CONFIG` and still mails real recipients; the error text points at it | FIX | Verified by the coordinator: an empty destination is not an email, so nothing is redirected. Template safe by default; a dev config that neither disables nor redirects is a WARN; a dev config outside dev and test is a WARN |
| 1 | MINOR | `funktor/messaging/src/jvmMain/kotlin/MessagingStartCheck.kt` | `DEV_WITHOUT_DEV_CONFIG` implies any dev config keeps mail away; no distinct text without a sender | FIX (m-a) | Coordinator-approved |
| 1 | MINOR | `funktor/messaging/src/jvmMain/kotlin/index_jvm.kt:104` | The debug log hook logs the subject raw, past `redacting` | FIX (m-b) | Coordinator-approved |
| 1 | MINOR | `funktor/messaging/src/jvmMain/kotlin/Email.kt` | `sourceName` with CR/LF or other control characters reaches the From header | FIX (m-c) | Coordinator-approved |
| 1 | MINOR | `funktor/messaging/src/jvmMain/kotlin/storage/EmailStoring.kt` | `withContent()` / `withAnonymizedContent()` return `EmailStoring`, so `.redacting` needs a cast | FIX (m-d) | Coordinator-approved |
| 1 | MINOR | `funktor-demo/server/src/test/kotlin/MessagingDemoTest.kt` | The realm cases cannot tell the config address from the old literal (same value) | FIX (m-e) | Coordinator-approved |
| 1 | MINOR | funktor/all, funktor/auth | The BLOCKED one-liners (test blueprint sender, `sourceName = senderName`) and a `NO_SENDER` e2e | FIX (m-f) | Allowed for this fix batch |
| 2 | MAJOR (domain; MINOR for security and impl) | `funktor/messaging/src/jvmMain/kotlin/MessagingStartCheck.kt` | `DEV_CONFIG_OUTSIDE_DEV` tells QA and staging to remove the dev config that keeps mail away from real customers | FIX (D) | Maintainer 2026-12-10: "Skip QA, reword". No finding on qa; reworded elsewhere; a dev config that neither disables nor redirects reports `DEV_CONFIG_DELIVERS` there, so the text is never false |
| 2 | MINOR | `funktor/messaging/src/jvmMain/kotlin/senders/OverridingEmailSender.kt` | `subject` and `subjectOverride` copied into the `EmailResult` attributes, which `StoringEmailHook` stores raw (`SentMessage.result`, `content.result`), past `redacting` | FIX (s1) | Coordinator-approved |
| 2 | MINOR | `funktor/messaging/src/jvmMain/kotlin/senders/aws/AwsSesSender.kt` | `source = "Acme <noreply@acme.com>"` plus a `sourceName` yields a nested address | FIX (s2) | Coordinator-approved: parse the source, then set the personal name, for the simple Source and the raw From |
| 2 | MINOR | `funktor/messaging/src/jvmMain/kotlin/MessagingStartCheck.kt` | `DEV_CONFIG_DELIVERS` in dev without a sender claims delivery | FIX (s3) | Coordinator-approved |
| 2 | MINOR | ticket, Proposed CHANGELOG | The `sourceName` control-character check is listed as Breaking; the auth realm effect is missing | FIX (s4) | Coordinator-approved |
| 2 | MINOR (record only) | `funktor/auth` `sendAuthEmail` | The reset, activation and cancel URL or token should go to `.redacting(...)` | RECORDED (s5) | Outside this track, see "Outside this track" |
| 3 (rung 2) | MINOR (all three) | `funktor/messaging/src/jvmMain/kotlin/senders/aws/AwsSesSender.kt:59` | The simple request is built outside the try; since s2 parses the source strictly, a blank or malformed source with a sourceName throws out of `send()`, no hook runs, `AuthRealm.sendAuthEmail` gets an exception | FIX (r3-1) | Verified by the coordinator |
| 3 | MINOR (impl, domain) | `funktor/messaging/src/jvmMain/kotlin/MessagingStartCheck.kt:48-51` | `DEV_CONFIG_DELIVERS`, reported outside dev since round 2, advises `disableEmails = true`, which in production discards all customer mail; the spec's `shouldNotContain "dev"` is case-sensitive and means nothing | FIX (r3-2) | Coordinator-approved |
| 3 | MINOR (record) | several | Debug line logs recipients; local/development/staging environments without a dev config; a redirecting dev config in prod only warns; ignoreDomains matches the redirected address; SendGrid without s2 parsing; `EmailAndPasswordAuth.kt:806` logs the address at WARN | RECORDED (r3-3) | QUESTIONs for the maintainer |
| 3 | NIT | `funktor/messaging/src/jvmMain/kotlin/index_jvm.kt:110` | The local `storing` shadows the import | FIX | Renamed to `policy` |

### Round-2 fix batch (2026-12-10)

- D: `MessagingStartCheck` outside dev and test: no dev config, nothing; one that neither disables nor redirects,
  `DEV_CONFIG_DELIVERS` (only with a provider); on qa (`KtorConfig.isQa`) nothing; elsewhere `DEV_CONFIG_OUTSIDE_DEV`,
  reworded: "mail is prefixed, and redirected or discarded as configured. On staging a redirect is intended; in
  production pass no devConfig to useSender." `DEV_CONFIG_DELIVERS` no longer says "in dev".
- s1: `OverridingEmailSender` no longer adds `subject` and `subjectOverride` to the result attributes (nothing read
  them); sender, destination and destinationOverride stay.
- s2: SES parses `source` first (`InternetAddress(source)`), then `setPersonal(sourceName, "UTF-8")`, for the simple
  Source and the raw From.
- s3: `DEV_CONFIG_DELIVERS` in dev only with a provider.
- s4: CHANGELOG below. s5: recorded under "Outside this track".
- Tests: `MessagingStartCheckSpec` (qa, `QA-2`, `qa7` with a redirect or disable: no finding; staging with a
  redirect and prod with disable: the reworded warning; prod, staging and qa with a delivering dev config:
  `DEV_CONFIG_DELIVERS`; prod with a dev config and no provider: only `NO_SENDER`; dev with a dev config and no
  provider: nothing; the text names staging and no longer says "dev"); `FunktorMessagingBuilderSpec` (dev config
  active, OTP subject redacted: neither the stored result nor `content.result` holds it); `AwsSesMimeSpec` (source
  `Acme <noreply@acme.test>` with a sourceName: simple Source and raw From both carry the sourceName once).
- Mutants (backup, mutate, run, restore, cmp; all restored): MD1 qa branch removed: KILLED (1); MD2 delivering
  branch outside dev removed: KILLED (2); MS1 subject copied into the result again: KILLED (1); MS2 the old nested
  `InternetAddress(source, sourceName)`: KILLED (1); MS3 dev DELIVERS without the provider check: KILLED (1).
- Suites of record (XML counts, at HEAD b91a62991): `:funktor:messaging:jvmTest` 109/0, `:funktor:auth:jvmTest`
  444/0, `:funktor-demo:server:test` 66/0, `:funktor:all:jvmTest` 713/0 (heavy runs under the heavy-build lock).

### Round-3 fix batch (2026-12-10)

- r3-1: `AwsSesSender` builds the simple request inside the try, like the raw message: a source that does not parse
  (blank, malformed) with a sourceName is a failed send (`success = false`), hooks run, nothing throws. Test on both
  paths.
- r3-2: outside dev a delivering dev config reports the new `DEV_CONFIG_DELIVERS_OUTSIDE_DEV` ("In production pass no
  devConfig to useSender; on staging or qa set destination to an inbox of yours"), which never advises
  `disableEmails`; `DEV_CONFIG_DELIVERS` is the dev text again ("runs in dev"). The spec asserts both, case and all.
- r3-3: recorded as QUESTIONs below. NIT: the debug hook's local `storing` is `policy`.
- Mutants: R1 the simple request built once more outside the try: KILLED (1, `AwsSesMimeSpec`); R2 outside dev the
  dev text reported again: KILLED (1, `MessagingStartCheckSpec`). Both restored, `cmp` clean.
- Suite: `:funktor:messaging:jvmTest` 110/0 (XML).

### QUESTIONs

- QUESTION (round 3): the debug line logs the recipient addresses, and insights serves logs without an auth floor
  today. Log a count or a user reference instead?
- QUESTION (round 3): environments named `local`, `development` or `staging` with a provider and no dev config mail
  real recipients without any finding (only `dev` counts as dev, only `test` as test).
- QUESTION (round 3): a redirecting dev config in production is only a WARN.
- QUESTION (round 3): `ignoreDomains` matches the redirected address, so the template's example could swallow
  redirected mail.
- QUESTION (round 3, NIT, pre-existing): SendGrid gets no s2 source parsing (a source carrying its own name).
- Note for the routes track (outside this ticket): `EmailAndPasswordAuth.kt:806` logs the user's address at WARN.

- QUESTION (1): "production without a sender" is read as every environment that is not `test` or `dev` (prod, qa,
  staging, ...), since in all of them the provider is consulted and mail would vanish. Narrower would be
  `KtorConfig.isProduction` (live, prod, production) only.
- QUESTION (1): dev without a devConfig is an error even when no sender is configured (nothing would be delivered).
  Read literally from the decision.
- QUESTION (1): the opt-out name `allowDevWithoutDevConfig()`, and `useSender { NullEmailSender() }` as the
  "no sender" opt-out instead of a new method.
- QUESTION (2): `#redacted` as the marker ("blanks"), like `#anonymized`; and `WithoutContent` still stores the
  subject as given, the debug log hook logs the subject, `CapturedEmails` keeps everything (test mode only).
- QUESTION (8): `MailingOverride.None` removed outright (public, no callers), not deprecated.
- QUESTION (round 2, D): on qa a dev config that neither disables nor redirects still reports
  `DEV_CONFIG_DELIVERS` ("Skip QA" read as: no `DEV_CONFIG_OUTSIDE_DEV` there); a disabling or redirecting one gives no
  finding. Without a provider `DEV_CONFIG_DELIVERS` is never reported (s3); outside dev `NO_SENDER` already says it.
  A dev config without a provider cannot be configured through `useSender` today; the check does not rely on that.
- QUESTION (R1-1, coordinator decision, maintainer may tighten): a dev config in dev that neither disables nor
  redirects is a WARN, not an error (decision 1 says "without devConfig"); a dev config outside dev and test is a
  WARN.

### Outside this track

- (Done in the round-1 fix batch, m-f:) `funktor/all` `StartCheckInsightsEnvironmentE2eSpec` boots `createBlueprint` in `prod` without a sender, so
  it now gets 2 errors and its `shouldNameOneErrorFrom(Insights)` fails. Fix in funktor/all: add
  `useSender { NullEmailSender() }` to the `messaging` block of `createBlueprint` in `index_testJvm.kt` (test mode
  never constructs it). Not run here.
- AuthRealm `sourceName = senderName` (3): done in m-f. RealmId KDoc in ultra:common (8): left for later.
- A home for an AppSpec E2E of `NO_SENDER` is funktor/all (its own blueprint); covered here at kontainer level.
- (Round 2, s5, record only:) funktor/auth `sendAuthEmail` should pass the reset, activation or cancel URL or token to
  `.redacting(...)` of its storing policy, so a non-URL secret never reaches the stored mail.

### Proposed CHANGELOG

- Breaking: funktor messaging stops the start outside test and dev without `useSender` (opt-out
  `useSender { NullEmailSender() }`), and in dev without a `MailingDevConfig` (opt-out `allowDevWithoutDevConfig()`).
  Test mode logs one warning. Hand-built kontainers with `funktorMessaging` need `AppStartFindings`.
- Breaking: `MailingOverride.None` removed.
- Breaking (binary): `EmailStoring.withContent()` and `withAnonymizedContent()` return `EmailStoring.WithContent`
  instead of `EmailStoring` (source compatible; recompile).
- Warnings at start for a dev config that neither disables nor redirects (with a provider; its own text outside dev),
  and for a dev config outside dev, test and qa. The debug log line no longer shows a subject the policy does not store.
- Features: auth mails carry the realm's `senderName` as the From display name.
- Features: `Email.sourceName`, the display name of the `From` header, for SES and SendGrid; stored with the sent
  message. `Email` refuses a `sourceName` with control characters: an auth realm whose `senderName` holds one now
  fails its auth mails. On SES a `source` that carries its own name (`Acme <noreply@acme.com>`) takes the
  `sourceName` instead. `EmailStoring.WithContent.redacting(secrets)` blanks given secrets in the stored subject and body.
- Fixes: SES fails the send instead of throwing when the source does not parse. The dev config's overriding sender no longer copies the subject into the send result's attributes, which
  were stored as they are, past `redacting`. SendGrid attachments kept their file name and MIME type swapped (named like the type, no type).
  funktor-demo: the dev overrides template used keys that config loading ignored.

### Docs made false (docs-site not edited)

- `docs-site/src/pages/ultra/funktor/messaging.astro` "Dev overrides" Aside: "Without a dev config the real sender is
  used directly": in dev that now stops the start unless `allowDevWithoutDevConfig()`. No word on the start check,
  `sourceName`, or `redacting`.
- same page, "Sent message storage": `withAnonymizedContent` "strips every link so a live token never reaches the
  database": links only; a non-URL secret needs `redacting`.
- `docs-site/src/data/llms/funktor.md` "Sent-message storage and anonymization": same "never holds a live ... token".
- A DOCS follow-up should wait until the AuthRealm half of (3) lands.

## History

- 2026-10-21: numbered ULTRA-00124 (was `docs/tasks/20260727-messaging-followups.md`).
- 2026-12-09: IN PROGRESS. IN REVIEW: implemented on wt/kraft-msg, waiting for the review gate.
- 2026-12-10: round 2 not clean (domain MAJOR on DEV_CONFIG_OUTSIDE_DEV); maintainer "Skip QA, reword"; fix batch D, s1 to s4 done, s5 recorded; waiting for round 3.
- 2026-12-10: round 3 (rung 2) clean; MINOR batch r3-1, r3-2, NIT done, r3-3 recorded as QUESTIONs.
- 2026-12-10: DONE. merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
