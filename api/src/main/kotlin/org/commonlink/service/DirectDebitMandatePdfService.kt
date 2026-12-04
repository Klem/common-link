package org.commonlink.service

import com.lowagie.text.Document
import com.lowagie.text.Element
import com.lowagie.text.Font
import com.lowagie.text.FontFactory
import com.lowagie.text.HeaderFooter
import com.lowagie.text.PageSize
import com.lowagie.text.Paragraph
import com.lowagie.text.Phrase
import com.lowagie.text.Rectangle
import com.lowagie.text.pdf.PdfWriter
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.util.IbanMask
import org.springframework.stereotype.Service
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Produces the PDF of a signed SEPA direct debit mandate (SEPA mandate sprint S4, decision 23), with OpenPDF (LGPL/MPL,
 * not iText). CommonLink's own document, built from what Qonto returns (RUM, signature date, IBAN, `client_id`) and from
 * our trace (signer, role, place, box, request time): it never reproduces the text signed on Qonto's page (decision 21).
 * It carries the mandatory mentions of a SEPA mandate: title, RUM, creditor name, address and ICS, debtor name, address
 * and account, recurrent type, date and place of signature. The IBAN is masked ([IbanMask]); the request IP is not
 * printed. Footer: creditor name, address and trade register mention.
 *
 * Pure function of its inputs (no database access); called once per mandate, by [DirectDebitMandateDocumentService].
 */
@Service
class DirectDebitMandatePdfService(private val creditor: SepaCreditorProperties) {

    private val parisZone = ZoneId.of("Europe/Paris")
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm").withZone(parisZone)

    companion object {
        /** Shown for a missing value (no address on the profile, no place on a mandate requested before V110). */
        const val NOT_PROVIDED = "non renseigné"

        /** Date format of the signature date, shared with the copy e-mail. */
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneOffset.UTC)

        /**
         * The signature date of [signedAt] as `dd/MM/yyyy`, read in UTC: Qonto returns a date at midnight UTC, which a
         * conversion to Paris time would not move but a time would make up.
         */
        fun signatureDate(signedAt: Instant?): String = signedAt?.let { DATE_FORMATTER.format(it) } ?: NOT_PROVIDED
    }

    /**
     * The PDF bytes of [mandate], signed (`APPROVED`), for its association [profile].
     *
     * @param mandate The signed mandate, with what Qonto returned and the trace.
     * @param profile The association whose account is debited.
     */
    fun generate(mandate: DirectDebitMandate, profile: AssociationProfile): ByteArray {
        val output = ByteArrayOutputStream()
        val document = Document(PageSize.A4, 50f, 50f, 60f, 60f)
        PdfWriter.getInstance(document, output)
        document.setFooter(footer())
        document.open()

        val titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18f)
        val subtitleFont = FontFactory.getFont(FontFactory.HELVETICA, 12f)
        val sectionFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11f)
        val normalFont = FontFactory.getFont(FontFactory.HELVETICA, 10f)
        val captionFont = FontFactory.getFont(FontFactory.HELVETICA_OBLIQUE, 9f)

        document.add(Paragraph("Mandat de prélèvement SEPA", titleFont).apply { spacingAfter = 4f })
        document.add(Paragraph("Récapitulatif établi par ${creditor.name}", subtitleFont).apply { spacingAfter = 20f })

        section(document, "Mandat de prélèvement", sectionFont)
        line(document, "Référence unique de mandat (RUM) : ${mandate.uniqueMandateReference ?: NOT_PROVIDED}", normalFont)
        line(document, "Type de paiement : récurrent", normalFont)
        line(document, "Statut : signé", normalFont)
        line(document, "Date de signature : ${signatureDate(mandate.signedAt)}", normalFont)
        line(document, "Lieu de signature : ${mandate.signaturePlace ?: NOT_PROVIDED}", normalFont, spacingAfter = 16f)

        section(document, "Créancier", sectionFont)
        line(document, "Nom : ${creditor.name}", normalFont)
        line(document, "Adresse : ${creditor.address}", normalFont)
        line(document, "Identifiant créancier SEPA (ICS) : ${creditor.ics}", normalFont, spacingAfter = 16f)

        section(document, "Débiteur", sectionFont)
        line(document, "Nom : ${profile.name}", normalFont)
        line(document, "Adresse : ${address(profile)}", normalFont)
        line(document, "Compte débité (IBAN) : ${IbanMask.mask(mandate.iban) ?: NOT_PROVIDED}", normalFont)
        line(document, "Identifiant client chez Qonto : ${mandate.qontoClientId ?: NOT_PROVIDED}", normalFont, spacingAfter = 16f)

        section(document, "Demande de signature", sectionFont)
        line(document, "Signataire : ${mandate.signerName}", normalFont)
        line(document, "Fonction : ${mandate.signerRole}", normalFont)
        line(document, "Habilitation à signer au nom de l'association : déclarée", normalFont)
        line(document, "Compte CommonLink : ${mandate.requestedByEmail}", normalFont)
        line(document, "Demande faite le : ${dateTimeFormatter.format(mandate.requestedAt)}", normalFont, spacingAfter = 24f)

        document.add(
            Paragraph(
                "Document établi par ${creditor.name} d'après sa trace de la demande de signature et les informations " +
                    "rendues par Qonto. Le mandat a été signé sur la page de Qonto ; ce document n'en reproduit pas le texte.",
                captionFont,
            ),
        )

        document.close()
        return output.toByteArray()
    }

    /** The association's address: the registered office line of the receipts, else postal code and city, else none. */
    private fun address(profile: AssociationProfile): String =
        profile.addressLine1?.takeIf { it.isNotBlank() }
            ?: listOfNotNull(profile.postalCode, profile.city).filter { it.isNotBlank() }.joinToString(" ").ifBlank { NOT_PROVIDED }

    /** Footer of every page: creditor name, address and trade register mention, centred, no border. */
    private fun footer(): HeaderFooter =
        HeaderFooter(
            Phrase(
                "${creditor.name} — ${creditor.address} — ${creditor.registration}",
                FontFactory.getFont(FontFactory.HELVETICA, 8f),
            ),
            false,
        ).apply {
            setAlignment(Element.ALIGN_CENTER)
            border = Rectangle.NO_BORDER
        }

    /** Adds a section [title] to [document]. */
    private fun section(document: Document, title: String, font: Font) {
        document.add(Paragraph(title, font).apply { spacingAfter = 6f })
    }

    /** Adds one line of [text] to [document], followed by [spacingAfter] points. */
    private fun line(document: Document, text: String, font: Font, spacingAfter: Float = 2f) {
        document.add(Paragraph(text, font).apply { this.spacingAfter = spacingAfter })
    }
}
