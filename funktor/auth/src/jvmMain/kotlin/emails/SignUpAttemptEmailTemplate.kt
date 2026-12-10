package io.peekandpoke.funktor.auth.emails

import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.funktor.messaging.templates.EmailLayout
import io.peekandpoke.funktor.messaging.templates.LocalizedEmailTemplate
import io.peekandpoke.ultra.i18n.Locale
import io.peekandpoke.ultra.security.user.EmailAddress
import kotlinx.html.h1
import kotlinx.html.p

/**
 * Sent to the owner of an ACTIVE account when someone signs up with its address. The sign-up answers exactly like a
 * fresh one, so this mail is the only place the attempt shows (ULTRA-00051). Carries no link.
 *
 * Subclass to replace it; the framework's rendering is [DefaultSignUpAttemptEmailTemplate].
 */
abstract class SignUpAttemptEmailTemplate :
    LocalizedEmailTemplate<SignUpAttemptEmailTemplate.Params>() {

    data class Params(
        val recipient: EmailAddress,
        val senderEmail: String,
        val senderName: String,
        val applicationName: String,
    )
}

/** The framework's default: minimal, unbranded, `en` + `de`. */
class DefaultSignUpAttemptEmailTemplate(
    /** Branding chrome. Supply your own to restyle these mails without rewriting them. */
    private val layout: EmailLayout = EmailLayout.default,
) : SignUpAttemptEmailTemplate() {

    override val fallbackLocale = Locale("en")

    override val renderers: Map<Locale, (Params, Locale) -> Email> = mapOf(
        Locale("en") to { params, locale -> renderEn(params, locale) },
        Locale("de") to { params, locale -> renderDe(params, locale) },
    )

    private fun renderEn(params: Params, locale: Locale): Email = authEmail(
        layout = layout,
        senderEmail = params.senderEmail,
        recipient = params.recipient,
        subject = "${params.applicationName}: Someone tried to sign up with your address",
        locale = locale,
    ) {
        h1 { +"You already have an account" }

        p {
            +"Someone tried to sign up with your email address. You already have an account, so nothing was changed. "
            +"If this was you, sign in or reset your password. If it was not you, you can ignore this mail."
        }

        authEmailSignature(locale, params.senderName)
    }

    private fun renderDe(params: Params, locale: Locale): Email = authEmail(
        layout = layout,
        senderEmail = params.senderEmail,
        recipient = params.recipient,
        subject = "${params.applicationName}: Jemand wollte sich mit deiner Adresse registrieren",
        locale = locale,
    ) {
        h1 { +"Du hast bereits ein Konto" }

        p {
            +"Jemand wollte sich mit deiner E-Mail-Adresse registrieren. Du hast bereits ein Konto, es wurde nichts "
            +"geändert. Falls du das warst, melde dich an oder setze dein Passwort zurück. Sonst kannst du diese Mail "
            +"ignorieren."
        }

        authEmailSignature(locale, params.senderName)
    }
}
