package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * CommonLink as SEPA creditor, bound from the `app.sepa-creditor` prefix (set once in `application.yml`, for every
 * profile): printed on the PDF of a signed direct debit mandate and in its copy e-mail (mandatory mentions of a SEPA
 * mandate: creditor name, address and ICS). Values taken from the site's legal notice; no default, so a missing key
 * stops the start instead of printing a blank creditor.
 *
 * @param name Legal name (`CommonLink SAS`).
 * @param address Registered office address, on one line.
 * @param ics SEPA Creditor Identifier, obtained through Qonto (decision 2).
 * @param registration Trade register mention, printed in the PDF footer (`RCS Antibes …`).
 */
@ConfigurationProperties(prefix = "app.sepa-creditor")
data class SepaCreditorProperties(
    val name: String,
    val address: String,
    val ics: String,
    val registration: String,
)
