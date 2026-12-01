package org.commonlink.entity

import jakarta.persistence.*
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Represents a confirmed donation from a [DonorProfile] to a [Campaign].
 *
 * [providerRef] identifies the payment provider transaction (e.g. "stripe:pi_..." or "mollie:tr_...").
 * [confirmedAt] is set when the payment is confirmed and the on-chain recording job is enqueued.
 */
@Entity
@Table(name = "donations")
class Donation(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "donor_id", nullable = false)
    val donor: DonorProfile,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id", nullable = false)
    val campaign: Campaign,

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    val amount: BigDecimal,

    /** Payment provider transaction reference. Format: "stripe:pi_..." or "mollie:tr_...". */
    @Column(name = "provider_ref", nullable = false, length = 255)
    val providerRef: String,

    /** Set when payment is confirmed and on-chain recording job is enqueued. */
    @Column(name = "confirmed_at")
    var confirmedAt: Instant? = null,

    /**
     * Instant from which this donation's money can fund a payout; null while it cannot. Provider-agnostic: for Mollie
     * it equals [confirmedAt] (the money is on the association's account at confirmation); for HelloAsso it is the
     * instant the provider's payout to the association is considered arrived, set at that transition and never
     * back-dated. Only donations with this instant enter the FIFO allocation and the payout balances.
     */
    @Column(name = "funds_available_at")
    var fundsAvailableAt: Instant? = null,

    /**
     * Payment method actually used, as reported by the provider (e.g. `creditcard`, `banktransfer`).
     *
     * Written once by [org.commonlink.service.MollieWebhookService] when the payment is confirmed,
     * and rendered as "Mode de versement" on the Cerfa receipt. Stays null for donations confirmed
     * without a webhook payload (reconciler path) — the receipt then prints "Non précisé" rather
     * than guessing.
     */
    @Column(name = "payment_method", length = 32)
    var paymentMethod: String? = null,

    /**
     * French accounting account of the donation, used by budget variance reporting and accounting exports.
     *
     * Default "7541" — « Dons manuels » (règlement ANC 2018-06). Donors are natural persons (contrat
     * type donateur), so 7542 « Mécénats » is never produced.
     */
    @Column(name = "type_code", nullable = false, length = 50)
    var typeCode: String = "7541",

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    /** Site tiers auto-déclaré via le snippet widget (best-effort, nettoyé à la saisie — ne pas faire confiance). */
    @Column(name = "source_site", length = 255)
    val sourceSite: String? = null,

    /** Snapshot d'identité à la date du don, requis pour le reçu fiscal Cerfa 2041-RD. */
    @Column(name = "donor_full_name", length = 255)
    val donorFullName: String? = null,

    /** Snapshot d'identité — ligne 1 de l'adresse postale. */
    @Column(name = "donor_address_line1", length = 255)
    val donorAddressLine1: String? = null,

    /** Snapshot d'identité — complément d'adresse (optionnel). */
    @Column(name = "donor_address_line2", length = 255)
    val donorAddressLine2: String? = null,

    /** Snapshot d'identité — code postal. */
    @Column(name = "donor_postal_code", length = 16)
    val donorPostalCode: String? = null,

    /** Snapshot d'identité — ville. */
    @Column(name = "donor_city", length = 128)
    val donorCity: String? = null,

    /** Snapshot d'identité — code pays ISO-3166 sur 2 lettres (ex. "FR"). */
    @Column(name = "donor_country", length = 2)
    val donorCountry: String? = null,

    /**
     * Date de naissance du donateur — **jamais alimentée par le widget**.
     *
     * Le formulaire de don la propose à titre facultatif, mais la valeur saisie sert uniquement au
     * filtrage gel puis est jetée : elle n'est pas conservée. La colonne subsiste pour le donateur
     * disposant d'un espace, qui pourra renseigner l'information ; le reçu fiscal l'imprime alors
     * (voir [org.commonlink.service.ReceiptService]).
     */
    @Column(name = "donor_birth_date")
    val donorBirthDate: LocalDate? = null,

    /** Ville de naissance — même régime que [donorBirthDate] ; le widget ne la collecte pas. */
    @Column(name = "donor_birth_city", length = 128)
    val donorBirthCity: String? = null,

    /** AML/CFT risk level recorded at donation time. Defaults to STANDARD. */
    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level", nullable = false, length = 20)
    val riskLevel: RiskLevel = RiskLevel.STANDARD,

    /**
     * Opaque correlation id minted before the Mollie redirect, carried on the return URL so the
     * `/return` page can poll [org.commonlink.dto.DonationStatusDto] without exposing [providerRef]
     * or any internal donor/campaign id. Null for donations created outside the public widget flow.
     */
    @Column(name = "public_ref")
    val publicRef: UUID? = null,
)
