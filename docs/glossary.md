# CommonLink — Glossary

> **Audience:** All team members (Tech, Sales, Marketing, Product, Ops)
> **Version:** 1.0 — March 2026
> **Format:** Each entry includes a definition and one or more tags indicating its domain.

**Tags legend:**
- `technical` — Engineering & infrastructure concepts
- `functional` — Product features & user-facing behavior
- `blockchain` — Web3, crypto & on-chain concepts
- `business` — Commercial, legal & strategic concepts
- `security` — Authentication, data protection & compliance

---

## A

### Access Token
A short-lived credential (valid 15 minutes) that authenticates a user's requests to the backend. It is a JWT (JSON Web Token) containing the user's ID, email, and role. Issued after login and automatically refreshed in the background.
`technical` `security`

### Account Merge
The mechanism that ensures one email address always corresponds to a single account. When a user who registered via email later signs in with Google (or vice versa), the two authentication methods are linked to the same account — no duplicates are ever created.
`functional` `security`

### Anonymous Donation
A toggle available to donors at the time of donation. When enabled, the donor's identity is hidden from the association and the public leaderboard, while the on-chain certification remains intact.
`functional`

### API (Application Programming Interface)
The "gateway" through which the frontend and backend communicate. The CommonLink API is a REST service that handles authentication, campaigns, donations, and profiles. All endpoints are documented via Swagger UI at `/api/docs`.
`technical`

### Annuaire des Entreprises (French Business Directory)
The official French government API (`api.annuaire-entreprises.data.gouv.fr`) used during association signup to verify SIREN numbers and retrieve organization data (name, city, legal status). Only entities with legal category 9220 (loi 1901 associations) are eligible.
`business` `functional`

### Apple Pay
One of the supported payment methods for donations. Allows one-tap payment using Touch ID or Face ID.
`functional`

### Association
One of the two user types on CommonLink. An association is a French non-profit organization (loi 1901) that creates fundraising campaigns, manages budgets, tracks milestones, and reports impact to donors. Identified by its SIREN number.
`business` `functional`

### Association Status
Compliance status of an association (`ACTIVE`, `ALERT`, `SUSPENDED`), separate from `VerificationStatus` (KYC). `ACTIVE` is normal. `ALERT` means a campaign report is open and awaiting compliance review — internal only, does not gate donations or public visibility. `SUSPENDED` means a report was confirmed founded; it blocks every campaign of the association from accepting donations until a compliance officer reactivates it. Reactivation does not reopen the `ComplianceAlert` that caused the suspension — that alert stays `CLOSED` with its `SUSPICIOUS` decision as the historical record; reactivation is a separate, later fact (`ASSOCIATION_REACTIVATED` journal entry).
`functional` `security`

### Association Card
The UI element displayed in the public discovery grid (landing page). Each card shows the association's name, cause, location, verification status, live campaign progress, key stats (total raised, donor count), and badges.
`functional`

### Association Profile
The extended profile attached to an association account. Contains: legal name, SIREN, city, postal code, contact person, description, and verification status. Pre-filled from the Annuaire des Entreprises during signup. The SIREN is optional (« SIREN, si votre association en a un », see SIREN): an association signed up with its RNA has none until it adds one.
`functional`

### Autosave
A behavior in campaign editing tabs (Info, Budget, Milestones) where changes are saved automatically to the backend after a short pause in user input (debounce). The association does not need to press a save button; a subtle saving indicator confirms each write. Implemented with a debounced `setTimeout` that resets on every keystroke.
`functional` `technical`

### Accounting export (Export comptable)
File an association downloads from its "Comptabilité" page (sidebar, "Gestion" group), or from the "Exporter cette campagne" shortcut of a campaign's payment journal (export window preset to that campaign, expenses, all dates), listing its accounting operations: **income** = confirmed donations arrived on the association's account (`confirmedAt` and `fundsAvailableAt` set, dated by `confirmedAt`; a HelloAsso donation not paid out yet is incomplete — no [[Payment date (accounting export)]] — and is neither shown nor exported until it arrives, while the campaign Donors tab and payment journal still list it), **expenses** = executed campaign payments (`Payout` with status `CONFIRMED`, dated by `confirmedAt`). Each line carries an account number, the account's official label and a category. Donations: account `7541` ("Dons manuels", ANC 2018-06), category "Dons". Payments: the account is the part of `typeCode` before `-`; preset types carry a detailed 3-digit account (`606-mat`, `625-dep`...), a code typed under "Other" is exported as typed. Official label and category come from the longest matching prefix in a hand-maintained reference table of accounting categories (category = the preset's plain label, else the official label; "Non classé" when nothing matches). A budget section receives the operations whose account starts with its code. The donor appears as in the campaign Donors tab ("Anonyme" for a donor who chose anonymity, never the civil name kept for the tax receipt), and every date is a Europe/Paris day. Two formats: [[BasiCompta]] (fixed) and [[Export profile]] (custom). Refunds are out of scope until a dedicated sprint. Introduced by the accounting-export sprint (`.tasks/accounting-export-sprint.md`).
`functional` `business`

---

## B

### Bénéficiaire
An organization that receives funds collected by an association. A beneficiary is identified by its SIREN (and optionally its SIRET) and can have multiple IBANs associated with it. Each IBAN can be verified via the VOP (Verification of Payee) service to ensure that the account holder corresponds to the registered organization.
`functional` `business`

### Badge (NFT Badge)
A non-transferable digital attestation awarded to donors and associations for reaching specific achievements. Badges are minted as soulbound tokens on-chain. They serve as proof of engagement, not as speculative assets. Examples include "Première Graine" (first donation), "Donateur Fidèle" (loyal donor), "Organisation Vérifiée" (verified org).
`functional` `blockchain`

### Badge Scope
Badges are categorized by scope: **org** (tied to the association overall, e.g. "100K Club"), **campaign** (tied to a specific campaign, e.g. "Objectif Atteint"), or **transparency** (tied to financial accountability, e.g. "Budget Équilibré").
`functional`

### Bank Setup Status / Payment Status (BankSetupStatus, PaymentStatus)
The status of an association's bank-account (payment provider) setup, as shown on its dashboard: `NOT_CONNECTED`, `NEEDS_DATA`, `IN_REVIEW`, `COMPLETED` or `BROKEN`. Computed by the association's **Payment Provider** from stored data only, with an optional provider-side link to complete onboarding and optional warnings. A display status, not a gate: `COMPLETED` means the provider finished its verification, while collecting also requires the **Provider Readiness** to be `READY`.
`technical` `functional`

### BCrypt
The password hashing algorithm used by the backend (strength 12). Passwords are never stored in plain text — only their BCrypt hash is persisted.
`security` `technical`

### Blockchain
A distributed, immutable digital ledger. CommonLink uses blockchain as a certification tool — not as a payment method. Think of it as a "public accounting book" where donation proofs are permanently recorded.
`blockchain`

### Budget (Campaign Budget)
The detailed financial plan of a campaign, structured in the French accounting format (charges vs. produits). Includes line items such as purchases, external services, personnel, grants, and in-kind contributions. Associations can publish a balanced budget to earn the "Budget Équilibré" badge.
`functional` `business`

### Budget prévisionnel
The forward-looking accounting plan for a campaign, split into two sides: **Charges** (expenses) and **Produits** (income/revenue). Stored as ordered sections with line items, each carrying a label and an estimated amount. The full structure is bulk-replaced on each save (no partial update). Exposed via `PUT /api/association/campaigns/{id}/budget`. When a section is added, its name field suggests the accounts of the reference table of accounting categories (`GET /api/association/accounting/categories`): class 6 in Charges, class 7 in Produits; picking one fills the code and the plain category, and a code typed by hand is still accepted.
`functional` `technical`

### BudgetSide
Enum that indicates which side of the budget a section belongs to: `EXPENSE` (Charges) or `REVENUE` (Produits). French display labels: _Charges_ and _Produits_.
`technical`

### Budget Variance (Écart)
The difference between a planned budget line and the corresponding actual spending at the end of a campaign. Displayed in the Reporting tab as `Écart = Réalisé − Prévisionnel` with a percentage column. A negative écart on charges means underspending (favorable); a positive écart means overspending. Computed per section row from the `ReportingSectionDto` returned by `GET /api/association/campaigns/{id}/reporting`.
`functional` `business`

### BasiCompta
Accounting software used by many small associations. Its import accepts one Excel sheet, no formulas, no empty cell inside the table, under 2 MB and under 900 lines; columns: a date (DD/MM/YYYY), an accounting label (text, the person's name helps its keyword-based auto-classification), and amounts (one signed column, or one column each for income and expenses). The tutorial prefers both the invoice/operation date and the payment date, in two columns, and BasiCompta asked for both (December 2026): CommonLink's BasiCompta format writes `Date d'opération` | `Date de paiement` | `Libellé comptable` | `Montant (€)` with a signed amount and at most 898 operations per file (899 lines with the header); a larger export is split into several files delivered in a .zip, to be imported in order. Source: the vendor's import tutorial and sample file in `app/minisite/`.
`functional` `business`

### Billing run (passage du 1er)
The monthly pass that calculates the [[CommonLink monthly invoice]]s of the previous month (`MonthlyInvoiceService`, triggered every 15 minutes (every hour in production) by `MonthlyInvoiceScheduler`, a `fixedDelay` sweep, no `cron`). The month billed is the one before the Paris month of `now − grace`: with the default grace of 1 hour (`BILLING_INVOICE_SWEEP_GRACE`), month M is billed from 1 a.m. (Paris) on the 1st of M + 1, so that a payment of 23:59 re-read by the HelloAsso reconciler is still in M. One row per billed month in `billing_runs`: inserted when the pass starts, completed once every association was invoiced; a completed month is never redone (one primary-key read per sweep). An association whose invoice fails is alerted (`BILLING_INVOICE_CALCULATION_FAILED`) and retried at the next sweep, the month staying open. A start on the 2nd catches up the 1st; several instances may run the pass at once, the unique constraints decide (no distributed lock). Collected donations still unbilled and older than the start of M − 1 are never billed automatically: an alert (`BILLING_DONATION_BELOW_FLOOR`) counts them and lists their associations (20 at most). A failure of the whole pass is alerted too (`BILLING_INVOICE_PASS_FAILED`). Disabled in tests (`app.billing.invoice-sweep.enabled: false`).
`functional` `technical`

### Billed donation (don facturé)
A donation collected that a [[CommonLink monthly invoice]] took, recorded in `billing_invoice_donations` (donation id → invoice id, nothing copied). The key on the donation guarantees a donation is billed once at most; an invoice's billed donations always sum exactly to its base. A donation collected for month M but confirmed after M's invoice was calculated (late notification) goes to the association's next invoice, the invoice of M + 1, on a late [[Invoice line]] of its own that cites M's invoice when there is one. Not to be confused with a donation "collected" ("encaissé"), which is any donation with `confirmed_at` set.
`functional` `technical`

### Baseline export (Export de référence) / New operation
An operation is **new** as long as it has not been included in any baseline export. Baseline exports are the association's very first export, then every export covering "since your last export", both income and expenses, all campaigns, in the default format. Newness is tracked per operation (which operations each baseline export contained), never by comparing dates: a HelloAsso donation or a Bridge payment confirmed after an export but dated before it is therefore never skipped. The rule is replayed by the backend, which rejects a baseline flag when the period, the directions or the campaign differ; the default format is a browser preference the server never sees, so the format is not checked. Two simultaneous exports of one association are serialized, so they never both count as the first export.
`functional` `technical`

---

## C

### Campaign (Campagne)
A time-bound fundraising initiative created by an association. Each campaign has a name, emoji, financial goal, start/end dates, a budget prévisionnel, milestones, a smart contract address, and a progress bar (raised vs. goal). Campaigns can be in status: `DRAFT`, `LIVE`, or `ENDED`.
`functional` `business`

### Campaign Completion Score
A percentage (0–100%) displayed in the campaign editor hero bar, representing how many of the five required readiness steps are complete: **Info** (name, goal, dates filled), **Budget** (balanced charges = produits), **Milestones** (at least one defined), **Payments** (at least one beneficiary configured), and **Reporting** (reporting data available). Clicking a step chip navigates directly to the corresponding tab. The score is computed client-side from the current `CampaignDto` on every render — no extra API call.
`functional`

### CampaignStatus
Enum representing the lifecycle of a campaign. Transitions are one-directional and strictly enforced by the backend: `DRAFT` → `LIVE` → `ENDED`. No backwards transition is allowed; `ENDED` is terminal. The transition is validated in `CampaignService` and throws a 422 if violated.
`technical` `functional`

### Campaign Report
A public, unauthenticated report of a campaign's content, submitted via a "Report this campaign" popup on the landing page (message + optional reporter e-mail, no account required). Raises a `CAMPAIGN_REPORT` `ComplianceAlert` on the owning association and moves its `AssociationStatus` to `ALERT`. Each submission writes its own append-only journal entry (`CAMPAIGN_REPORTED`), so a second report received while the first alert is still open is not lost. If the compliance officer rules the report founded (`SUSPICIOUS`), the association moves to `SUSPENDED`; otherwise it clears back to `ACTIVE` provided no other report is still open.
`functional` `security`

### CGU / CGV / PRIVACY (Terms of Use / Terms of Sale / Privacy Policy)
CGU (Conditions Générales d'Utilisation), CGV (Conditions Générales de Vente) and, since 2026-11-24,
PRIVACY (the privacy policy) are versioned legal texts stored in `legal_document` (one immutable row per version). Since 2026-11-16 the CGU and CGV are the
landing site's final texts: `CGU` = the donor terms (`legal.cguDonors`), `CGV` = — despite its
historical name — the beneficiary-organisation terms (`legal.cguAssociations`); there are no separate
terms of sale. `PRIVACY` = the privacy policy (`legal.politiqueConfidentialite`, page
`/politique-confidentialite`; DB CHECK constraints widened by `V99__legal_document_privacy.sql`). See **Legal Document Version** for how they are injected and versioned. A
`LegalAcceptance` row proves that a donor or an association expressly accepted a given version —
document type, the version **displayed to them** (refused with 409 `LEGAL_VERSION_OUTDATED` if no
longer current), timestamp, and a snapshot of the signatory's name/e-mail taken at acceptance time
(never re-read from the live profile, which could change afterwards). Donors accept the CGU and
PRIVACY (`LegalAcceptanceService.DONOR_DOCUMENTS`), fresh on every donation, one row per document (a
transactional act; donations before 2026-11-16 also carry a CGV row). PRIVACY is accepted through the
GDPR checkbox (`consent`, "J'ai pris connaissance de la politique de confidentialité"), recorded since
2026-11-24 with the displayed `privacyVersion`. An association accepts its own terms — the `CGV`
document (before 2026-11-16 it was `CGU`) — and, since 2026-11-24, PRIVACY
(`LegalAcceptanceService.ASSOCIATION_DOCUMENTS`), once per version, at login (post-login gate, UI
only, pending documents shown one after the other, CGV first;
`POST /api/association/legal-acceptance/{documentType}`) or at campaign-publish time
(server-enforced, one checkbox per pending document, every pending document checked before any row
is written), reused for later campaigns until the version changes. The CGV publish request fields keep
their historical names `cguAccepted`/`cguVersion` (PRIVACY: `privacyAccepted`/`privacyVersion`); a
missing acceptance of either is refused with the historical reason `CGU_NOT_ACCEPTED`. Registered
donor accounts, compliance officers and admins accept nothing at login. CGU/CGV acceptance is required by the ACPR public-collection notice and, for the association, the sole protection
CommonLink has under art. 1740 A CGI in the declarative tax-receipt model (no rescrit fiscal required
as of the 04/08/2026 decision) if a receipt is later challenged. Separate from the fiscal mandate
(`FiscalMandate` entity, `eligibility` + `accepted`), which authorises tax-receipt issuance and is
signed independently.
`functional` `security` `business`

### Legal Document Version
Identifier of one immutable CGU/CGV/PRIVACY text in `legal_document.version`: `<effective date>-<first 12 hex
of the SHA-256 of the content>` (e.g. `2026-09-09-a1b2c3d4e5f6`). The effective date is read from
the text's "Version en vigueur au …" line, so two texts published the same day still get two
versions. At startup `LegalDocumentSeeder` reads the landing site's `messages/fr.json` (bundled into
the API jar at build time), converts each text into structured JSON (`content_format = JSON_V1`:
title, optional intro, articles — optionally with a `table` —, paragraphs as text segments with
absolute links and optional `bold` runs — no HTML, no CSS; unused optional fields are omitted from the
serialized form, so adding them left the CGU and CGV versions unchanged) and
inserts it if that version is absent; the newest row is the current version, in force at once. A
version already stored with a different hash stops the boot. Rows are never updated or deleted.
`functional` `technical`

### Campaign Category (Cause)
What a **campaign** funds — not what the association is. Exactly one per campaign, chosen in the campaign editor (`CampaignCause` enum, stored in `campaigns.category`): Solidarité, Alimentation, Santé, Enfance & éducation, Animaux, Handicap, Environnement, Culture, Sport, Droits & citoyenneté, Autre. Boundaries: food aid and agriculture belong to Alimentation, disability sport to Handicap. **Autre** can be chosen but is never displayed publicly (no discovery chip, no badge). On `/projets` a cause chip only appears when at least one live campaign has it.
`functional`

### Card Payment
The default payment method for donations. Supports Visa and Mastercard via a standard card flow.
`functional`

### Collection Cap (Plafond de collecte)
The maximum a campaign may collect: `goal × (1 + margin)`, where the margin is a platform-wide setting (`app.donation.cap.margin-percent`, default 10%). Checked at payment initiation, before the provider is called — a donation above the cap is **refused, never refunded**, since by the time a payment is captured the fiscal receipt is numbered, hashed on-chain and emailed. Amounts held by payment sessions still open count against the cap for `app.donation.cap.reservation-ttl` (default 30 min), so simultaneous checkouts cannot collectively overshoot. Exposed to the widget as `remainingCapacity`; enforced by `DonationCapService`, which raises a 409 carrying `code: COLLECTION_CAP_EXCEEDED`.
`functional` `business` `technical`

### Certification (On-Chain)
The act of recording a donation proof on the blockchain. This includes the amount, date, and campaign reference. Once recorded, the certification is permanent, tamper-proof, and publicly verifiable. The donor does not interact with the blockchain directly — certification happens automatically in the backend.
`blockchain` `functional`

### Curator registry pre-check (contrôle des registres)
The best-effort legal-existence scan of an association in the French public registries (Recherche d'entreprises, INSEE Sirene, JOAFE, BODACC) run for the curator's KYC review (`AssociationRegistryCheckService`). Each scan is stored append-only as one `association_registry_checks` row (LCB-FT audit trail); when the curator decides, the row that informed the decision is frozen on the profile (`decision_registry_check_id`). It never blocks nor decides anything by itself. Its SIREN serves as a fallback when the profile has none: for the Mollie onboarding context and for the Qonto client (billing sprint F2 bis), both reading the decision's row, otherwise the most recent one.
`compliance` `technical`

### Contribution Donut
A visual chart in the donor dashboard showing the proportion of the donor's contribution relative to the total raised amount for a given campaign.
`functional`

### Complement Requested
Bank account tab state meaning Mollie sent the dossier back for more information: the connection is `NEEDS_DATA` **and** a sync has already observed `IN_REVIEW` for it (`in_review_observed`, V84, never reset). Exposed as `complementRequested` in the KYC status DTO. Only as reliable as the observations: an `IN_REVIEW` phase shorter than the sync interval (5 min) is never observed, and with `disable-onboarding-sync` true (local, staging) it cannot appear at all. See [[Mollie Status Sync]].
`functional` `integration` `association`

### CORS (Cross-Origin Resource Sharing)
A security mechanism that restricts which domains can communicate with the backend API. Only the authorized frontend URL is allowed — no other website can make requests to the API.
`technical` `security`

### Cash-out (HelloAsso) — Versement
A HelloAsso payout: the transfer by which HelloAsso pays an association's collected money out to its bank account,
on request (the association triggers it in its HelloAsso space; not possible through the public API) or monthly
(around the 10th). Identified by `idCashOut`; one payout groups CommonLink donations of several campaigns with the
association's other HelloAsso payments (memberships, ticketing) and may be lowered by refunds — hence the **Cash-out
net total**. HelloAsso sends no notification for it: CommonLink polls each payment (**Cash-out tracking**).
`functional` `association`

### Cash-out tracking (HelloAsso) — Suivi des versements
How CommonLink learns that the money of a confirmed HelloAsso donation reached the association's bank account. At
confirmation, the paying HelloAsso payment is recorded (`helloasso_donation_funds`, one row per donation); a pass
(`HelloAssoCashOutSyncExecutor`, scheduled and on-demand, at most one per association per 15 minutes; first scheduled pass minutes after startup, then every 24 hours) re-reads each payment (`GET /v5/payments/{id}`) and maps its `cashOutState` to a **Funds state**
(`HelloAssoFundsStateMapper`): `AT_PROVIDER` → `PAYOUT_PREPARING` → `IN_TRANSIT` (paid out) → `AVAILABLE` after the
**Settlement delay**, a **Transfer receipt confirmation** or a **Manual funds release**, or `WITHDRAWN` on
refund/contestation. The way a row became available is kept (`receipt_confirmation_mode`: `AUTO`, `MANUAL`,
`CURATOR_RELEASE`). Only `AVAILABLE` donations count in the **Available
balance** and the **FIFO Donation Allocation**; `funds_available_at` is set at the transition, never back-dated. Only
HelloAsso ids and states are stored, never payer data. See `docs/legal/mise-a-disposition-fonds-helloasso.md`.
`functional` `technical` `association`

### Cash-out net total (Montant net d'un versement)
The amount of a HelloAsso payout as it reaches the association's bank account: Σ credits − Σ debits of HelloAsso's
payout export (`GET /v5/organizations/{slug}/cash-out/{id}/export`). It can differ from the sum of CommonLink's
donations in the payout: the payout also carries the association's other HelloAsso payments, and refunds or
contestations are debited from it. Read lazily once per payout (`HelloAssoCashOutTotalService`); only the total is
stored (`helloasso_cash_outs`), never an export row (third-party payers' data). Export unit (euros or cents) is
configurable, `app.payments.helloasso.cashout-export-amount-unit`, provisional `EUROS` (question U3). Null when unreadable.
`functional` `technical` `association`

### Campaign funds (Où en sont vos dons)
The server-computed read model of a campaign's money for the Payments tab (`CampaignFundsService`,
`GET /api/association/campaigns/{id}/funds`): `raised`, split into `atProvider`, `payoutPreparing`, `inTransit`,
`available` (they add up to `raised − withdrawn`), `paidOut`, `pendingPayouts`, `disbursable` (the **Available
balance** function of the creation check, clamped at 0), the campaign's HelloAsso payouts (`cashOuts[]`), curator
releases (`manualReleases[]`) and the tracking state (`lastSyncAt`, `syncError`, `nextRefreshAvailableAt`). Each
donation counts by its own provider reference, not by the association's current provider. The front adds nothing.
`POST …/funds/refresh` asks for a tracking pass (at most one per association per 15 minutes, always `200`).
`functional` `technical` `association`

### Settlement delay (settlement safety delay, Délai de sécurité)
The number of **TARGET2 business days** after HelloAsso's payout date (or, missing it, after the payout was first
seen) after which a paid-out HelloAsso donation becomes available on its own: 2 by default
(`app.payments.helloasso.cashout-settlement-business-days`, provisional CEO decision Q1). TARGET2 business days exclude
weekends, 1 January, Good Friday, Easter Monday, 1 May, 25 and 26 December (`BusinessDayCalendar`, Europe/Paris).
`functional` `technical`

### Cash-in eligibility (isCashInCompliant)
Whether HelloAsso lets an organization receive payments right now, read from HelloAsso's API (`isCashInCompliant` of `GET /v5/organizations/{slug}`, returned to an organization admin, which an association API key is). CommonLink reads it at linking, on the association's request (at most once a minute), on its return to the page, every 2 h while not eligible, daily once eligible, and after any HelloAsso organization notification — never by creating a test payment. A linked HelloAsso association collects only while eligible; one that was eligible and is not any more is shown as suspended.
`technical` `compliance`

### CommonLink monthly invoice (facture mensuelle de CommonLink)
The invoice CommonLink addresses to an association for one month (`billing_invoices`, entity `BillingInvoice`): one per association and per month, guaranteed by the unique constraint `(association_id, period_month)`; none without a donation to bill (it may carry a late line only, when the association had no donation in the billed month). Base = the donations collected ("dons encaissés", `confirmed_at` set, Paris month) it took, whatever the campaign's or the association's status ([[Billed donation]]). One [[Invoice line]] per source month of those donations (1 to n; at most 2 with the billing floor: the month line and a late line for the previous month); on each line, 8 % excluding VAT of the line's base, rounded to the cent (`HALF_UP`, which can never differ from another mode here), then VAT 20 % of that amount, rounded to the cent, line total = net + VAT. The invoice's base, net, VAT and total are the sums of its lines, VAT included (Qonto's method: VAT rounded on each line, then summed), written with the lines from the same calculation (`BillingCalculator.computeInvoice`): guaranteed by the code, not by a trigger. Both rates are frozen on the row and on each line. An invoice calculated before the lines existed (V116) has none. Calculated by the [[Billing run]] in status `CALCULATED`, then (billing sprint F4, [[Invoice issuance]]) `ISSUING` (written before the creation call at Qonto), `ISSUED` (created at Qonto, numbered by Qonto, totals equal to ours), `SENT` ([[Invoice e-mail]] sent), or `BLOCKED` (Qonto's totals differ from ours, or several Qonto invoices match after an uncertain creation: neither sent nor debited, to cancel at Qonto by hand); the reason an invoice waits or is blocked is kept in `issue_problem`. Then (billing sprint F5, [[Billing debit]]), for an invoice announced as a debit: `DEBITING` (debit requested at Qonto), `PAID` (debit settled, or already paid at Qonto; `paid_at`, then `qonto_marked_paid_at` once marked paid at Qonto) or [[Settlement failed]]. Then (billing sprint F6, V120) after a failed debit: `NOTICE_DUE` (the next [[Debit presentation]] is to announce by its [[Presentation notice]]) or [[Transfer due]]; contested invoices carry `contested_at` ([[Invoice contestation]]). An invoice still due is found paid by the [[Transfer re-read]] (an invoice announced as a transfer is `PAID` once Qonto shows it paid). Shown to its association on the Billing screen once sent (billing sprint F8, `GET /api/association/billing/invoices`), with its [[Display status (billing)]]; never while `CALCULATED`, `ISSUING`, `ISSUED` or `BLOCKED`. Never called "commission" on screen.
`functional` `technical`

### Current-month estimate (estimation du mois en cours)
What the current Paris month would be billed if it ended now (`MonthlyInvoiceService.estimate`): the donations the next [[Billing run]] would take for the association (collected, unbilled, in the current month, plus the previous month's late ones once that month is closed), grouped into lines and totalled exactly as the pass does (`BillingPeriod.bySourceMonth`, `BillingCalculator.computeInvoice`): the totals of the invoice the pass would write, a late donation rounded on its own line. Computed on read, never stored. Shown in the « Ce mois-ci » block of the association's Billing screen (`GET /api/association/billing/summary`, billing sprint F8) with the donations it counts (Paris day, campaign, amount): `MonthlyInvoiceService.estimateWithDonations` reads them once (`BillingInvoiceRepository.findBillableDonationDetails`, the pass's selection plus the campaign name), so that the totals and the list never disagree.
`functional` `technical`

### Display status (billing) (statut affiché d'une facture)
What the association reads about one of its [[CommonLink monthly invoice]]s on its Billing screen (billing sprint F8, `BillingInvoiceDisplayStatus`, computed by `BillingInvoiceDisplay.of` at each read, never stored), with a date for some: `SETTLED` « Réglée le » (Paris day of `paid_at`), `CONTESTED` « Contestée », `TO_PAY_BY_TRANSFER` « À régler par virement » ([[Transfer due]], an invoice sent as a transfer invoice, and a [[Settlement failed]] one refunded as unauthorized or for want of a mandate in force), `REFUSED` « Refusé » / `REFUNDED` « Remboursé par votre banque » (`NOTICE_DUE`, from the last debit: rejected or returned; `POSTPONED` without a date when the notice still to send is a `RETRY`), `DEBIT_SCHEDULED` « Prélèvement prévu le », `REFUSED_RETRY` « Refusé, nouvelle tentative le », `REFUNDED_RETRY` « Remboursé par votre banque, nouvelle tentative le », `POSTPONED` « Reporté au prélèvement du » (an invoice waiting for its debit on the announced date, qualified by the last [[Presentation notice]] sent and not canceled for that very date) and `DEBIT_SENT` « Prélèvement envoyé le » (its debit left for the bank: collected, or its date reached). Paid wins over contested, contested over the rest. Only invoices sent to the association are shown (`SENT`, `DEBITING`, `NOTICE_DUE`, `TRANSFER_DUE`, `PAID`, `SETTLEMENT_FAILED`); never `CALCULATED`, `ISSUING`, `ISSUED` nor `BLOCKED`. The values are an API contract with the front, which holds the labels: never renamed. CommonLink's bank details (`BILLING_TRANSFER_IBAN`, `BILLING_TRANSFER_BIC`) are shown with an invoice only when it is `TO_PAY_BY_TRANSFER` (« Régler par virement »), or `POSTPONED` by e-mail 5 until the early transfer deadline that e-mail gives (« Régler plus tôt par virement », `BillingInvoiceDisplay.earlyTransferDeadline`).
`functional` `technical`

### Invoice line (ligne de facture)
One line of a [[CommonLink monthly invoice]] (`billing_invoice_lines`, entity `BillingInvoiceLine`, billing sprint F3 bis): the donations of one source month (the Paris month of their `confirmed_at`), with their base, 8 % net, VAT and total, rounded to the cent on that line (`BillingCalculator.compute`) and stored once: read back, never recalculated. The **month line** holds the donations of the billed month; a **late line** (`isLate`), those of an earlier month still unbilled (collected after that month's invoice was calculated, late notification, J19, or of a month left without invoice), and cites that invoice of the same association (`referenced_invoice_id`) when there is one, nothing otherwise (the association had no other donation that month, or that month's invoice was never calculated). One line per invoice and source month (unique `(invoice_id, source_month)`); the database also guarantees that a line's billed month is its invoice's (`period_month` copied, composite key), that no source month is after it, that the month line cites nothing and that a cited invoice is the one of the source month (composite key); "same association" is guaranteed by the code. No text is stored: the title (« Commission CommonLink 8 % HT ») and description are built at [[Invoice issuance]] (`MonthlyInvoiceTexts`). A late line reads « Dons encaissés en {mois} non facturés jusqu'ici (base : …) » whether or not it cites an invoice (Julian's answer J25, 10/12/2026): the cited invoice's number is never printed, but the citing invoice still waits until the cited one has its Qonto number.
`functional` `technical`

### Invoice issuance (émission de la facture)
The issue of a [[CommonLink monthly invoice]] at Qonto and its sending (billing sprint F4, `MonthlyInvoiceIssueService`, then `MonthlyInvoiceDeliverer`), run by the same 15-minute sweep right after the [[Billing run]], driven by the invoice's status so that a failed or uncertain issue is taken up again; on in production, off locally and on staging (`BILLING_INVOICE_ISSUE_ENABLED`). Before any call that writes at Qonto, the invoice must have lines summing to it, every cited invoice numbered and not blocked, a contact e-mail, and its [[Qonto client]] completed; otherwise it waits (`issue_problem`, one technical alert per change of reason). Then `ISSUING` is committed with the dates (issue date = the Paris day of the call; due date = the 15th of that month when the issue is on the 5th at the latest, otherwise the 15th of the next month: at least 10 days, a code constant), and the invoice is created at Qonto: one item per [[Invoice line]] (title « Commission CommonLink 8 % HT », description built by `MonthlyInvoiceTexts`), `settings.transaction_type: services`, payable by transfer to CommonLink's [[Qonto receiving account]]. Qonto's total and VAT equal to ours → `ISSUED` with Qonto's id, number and dates; different → `BLOCKED`. An answer lost leaves it `ISSUING`; once its 10-minute lease ends it is searched at Qonto by client and billed month ([[Uncertain outcome (Qonto write)]]): one found is adopted, none is created again, several block it. Then its [[Invoice PDF (stored)]] is kept and its [[Invoice e-mail]] sent (`SENT`).
`functional` `technical`

### Invoice e-mail (e-mail de facture)
CommonLink's e-mail of a monthly invoice, to the association's contact e-mail (`EmailService.sendMonthlyInvoice`, billing sprint F4): the prior notification of the debit. Two versions: the invoice was accepted by Qonto for the e-invoicing network (`send_by_einvoice`, when Qonto reads the client as reachable and `BILLING_E_INVOICING_ENABLED` is on) → no PDF attached; otherwise, or when Qonto refuses (alert `QONTO_E_INVOICE_SEND_REFUSED`) → the PDF attached. Two settlement blocks: with an approved direct debit mandate when it leaves, the amount, the date of the debit, the masked debited account, the RUM and the ICS; without one, a transfer to CommonLink's IBAN and BIC by a date, the invoice number as reference. Both dates are the [[Announced settlement date]]: the due date, or the next 15th when the e-mail leaves too late for it (one sentence then says the printed due date is moved, without penalty). A link to the home of the association's space (`BILLING_INVOICES_PAGE_PATH`, until the Billing tab exists). Retried at each pass until sent, the date computed on the day it actually leaves (a duplicate stays possible after a stop between the send and its record); its instant (`sent_at`), channel, what it announced (`announced_settlement`) and the announced date (`announced_settlement_date`) are recorded. Never corrected once sent (account change, mandate revocation). An invoice `ISSUED` for more than 24 hours (`issued_at`) that still waits for its PDF or for Qonto records `QONTO_DELAYED` and raises one technical alert. Texts pending Julian's validation; the debit version announces the [[Debit reminder]] 5 days before. The e-invoicing sending is not available in Qonto's sandbox and was never proven before production.
`functional` `technical`

### Announced settlement date (date annoncée)
The date the [[Invoice e-mail]] announces (`billing_invoices.announced_settlement_date`, V118, Klem's decision of 09/12/2026): the date of the debit, or the deadline of the transfer. It is the invoice's due date when the e-mail leaves at least 10 days before it (Paris day), otherwise the next 15th that leaves 10 days (`BillingPeriod.announcedSettlementDateOf`): never a past date, never less than 10 days of notice, never before the due date (CHECK). The Qonto invoice keeps its printed due date and no penalty applies; each move raises the technical alert `BILLING_INVOICE_SETTLEMENT_POSTPONED`. The debit (billing sprint F5) happens at this date.
`functional` `technical`

### Billing debit (prélèvement d'une facture)
The SEPA direct debit of one [[CommonLink monthly invoice]] whose [[Invoice e-mail]] announced a debit (`billing_debits`, entity `BillingDebit`, billing sprint F5, V119): one [[Qonto one-off direct debit]] per invoice, of its total including VAT, on its [[Announced settlement date]], the invoice number as reference, under the association's approved mandate. Created by `BillingDebitService` in the same 15-minute sweep as the [[Invoice issuance]], inside the [[Debit creation window]]; on in production, off locally and on staging (`BILLING_DEBIT_ENABLED`). Before the call, the mandate is re-read at Qonto (approved, with its RUM, not lapsed at the debit date, signed before the Paris day the e-mail left) and so is the Qonto invoice (already paid → the invoice is `PAID` without debit). The row is written `REQUESTED` and the invoice `DEBITING` before the call (one debit per invoice and date: unique `(invoice_id, collection_date)`); an answer lost is searched at Qonto after the 10-minute lease ([[Uncertain outcome (Qonto write)]]): one found is adopted, none is created again inside the window, several keep the oldest and cancel the others at once (alert). An amount returned by Qonto that differs cancels it at once. Statuses: `REQUESTED`, `SCHEDULED`, `COLLECTED` (`on_hold`), `SETTLED` (`completed`), `FAILED` (`declined`, `rejected`, `canceled`), `REVERSED` (`returned`, `refunded`), `REFUSED` (by Qonto), `CANCELED` (by CommonLink). Followed by re-reading its [[Qonto direct debit collection]] every hour, a settled one once a day for 70 days (refund window); no Qonto webhook is used. Settled → the invoice is `PAID` and marked paid at Qonto. Failed or reversed (billing sprint F6, Julian's reason table of 10/12/2026, `BillingDebitFailureClassifier`, the ISO code first, Qonto's reason group as a fallback, `returned` read as `rejected`): revocation (MD01, AC06) → [[Transfer due]]; our side (configuration, eligibility, debit not enabled, limit), refused or canceled by Qonto → presented again by a `RETRY` [[Presentation notice]], not counted, never a transfer (Julian, 15/12/2026); refund as unauthorized (MD01) → [[Settlement failed]]; anything else → the next [[Debit presentation]], or [[Transfer due]] after the 3rd or for a refund once the mandate ended. A debit CommonLink cancels itself (transfer received, contestation) is `CANCELED` and no longer followed. A reversed invoice that CommonLink marked paid at Qonto is marked unpaid there again (`unmark_as_paid`).
`functional` `technical` `business`

### Debit creation window (fenêtre de création du prélèvement)
The days a [[Billing debit]] can be created at Qonto: from the 4th to the 3rd TARGET2 business day before its date (`BillingPeriod.debitCreationDayOf`, `lastDebitCreationDayOf`; Qonto requires 3 business days of notice): 11 and 12 January 2027 for a debit on Friday 15 January. Before it, nothing is done; after it, the invoice is not debited this time: alert, and presented again by a `RETRY` [[Presentation notice]] (since 16/12/2026; handled by hand before). Qonto unreachable during the window: retried at each pass, alerted on its last day.
`functional` `technical`

### Debit reminder (rappel de prélèvement)
CommonLink's e-mail 5 days before a [[Billing debit]] (`BillingDebitReminderService`, `EmailService.sendDirectDebitReminder`, `billing_debit_reminders`), since Qonto does not notify the association (`notify_client` false): one per association and debit date (primary key), sent when the date is 1 to 5 days ahead, to the contact e-mail, listing the invoices of that date the mandate will debit (number, month, amount), their total, the masked account, the RUM and the ICS. Claimed with a 10-minute lease before sending, released when the e-mail fails (sent again at the next pass). No contact e-mail → no reminder, an alert. The [[Invoice e-mail]] announces it in one sentence.
`functional` `technical`

### Settlement failed (règlement en échec)
The status `SETTLEMENT_FAILED` of a [[CommonLink monthly invoice]] announced as a debit and not paid by it, with the reason in `settlement_problem`: not debited (`NO_MANDATE_IN_FORCE`, `MANDATE_REPLACED`, `QONTO_INVOICE_NOT_PAYABLE`), or refunded as unauthorized (`DEBIT_REVERSED`). Since 16/12/2026 (Julian's rule of 15/12, V123), a failure caused by Qonto or by CommonLink (debit not created in time, creation refused by Qonto, amount mismatch, rejected on our side, declined or canceled by Qonto, [[Invoice contestation]] lifted after the reminder day) is no longer a settlement failure: the invoice is presented again by a `RETRY` [[Presentation notice]]. Each raises an alert also copied to the finance address (`APP_FINANCE_NOTIFICATION_EMAIL`, when set); the bank's reason group and code are kept on the debit, and `no_mandate`, `account_closed` or `wrong_bank_details` are flagged as a probable revocation. Handled by hand: no new presentation, no e-mail to the association, no transfer request; the Billing screen shows « À régler par virement » for `DEBIT_REVERSED`, `NO_MANDATE_IN_FORCE` and `MANDATE_REPLACED`, and hides `QONTO_INVOICE_NOT_PAYABLE`.
`functional` `business`

### Settlement alert (alerte de règlement)
A technical alert about the settlement of a [[CommonLink monthly invoice]] that someone must act on (`TechnicalAlertKind` with `finance = true`): `BILLING_DEBIT_NOT_PRESENTED`, `BILLING_DEBIT_FAILED`, `BILLING_DEBIT_REVERSED`, `BILLING_DEBIT_DUPLICATE_CANCELED`, `BILLING_INVOICE_TRANSFER_DUE`, `BILLING_DEBIT_TRANSFER_OVERLAP`, and three about a [[Suspension for non-payment]]: `BILLING_SUSPENSION_LIFTED` (lifted automatically, never by hand; says whether the collection is restored), `BILLING_MANDATE_SIGNED_WHILE_SUSPENDED` (once per mandate, with the invoices taken up) and `BILLING_SUSPENSION_NOTICE_WAITING` (a [[Suspension notice]] that cannot leave: no contact e-mail, nothing due to name, refused by the mail server, unexpected failure). Sent to the technical mailbox and copied to the finance address (`APP_FINANCE_NOTIFICATION_EMAIL`, meant for finances@common-link.org) when it is set and differs; nothing is sent when the technical mailbox is not set. Each gives the association, the invoice number and the amount (none when a suspension alert is not about an invoice), what happened and the next step; never an IBAN, an e-mail address nor a SIREN. Not a reminder: an invoice that stays [[Settlement failed]] raises no new alert.
`functional` `technical`

### Debit presentation (présentation d'un prélèvement)
One attempt to debit a [[CommonLink monthly invoice]] (`billing_invoices.presentation`, 1 to 3, billing sprint F6, V120): 1 = the date of the [[Invoice e-mail]]; 2 = new presentation after a rejection or a refund, on the first TARGET2 business day at least 10 days after its [[Presentation notice]] (`BillingPeriod.representationDateOf`); 3 = [[Postponement]]. Each one is a new [[Billing debit]] row (another date), created by the same window and reminded 5 days before. The failure of the 3rd → [[Transfer due]] with the article 31 alert.
`functional` `technical`

### Retry presentation (nouvelle présentation non comptée)
A new [[Debit presentation]] of a [[CommonLink monthly invoice]] after a debit that failed or could not be made through no fault of the association (Julian's rule of 15/12/2026, V123): declined or canceled by Qonto, rejected for a reason on CommonLink's side, not created at Qonto within the [[Debit creation window]], creation refused by Qonto, created with another amount, or an [[Invoice contestation]] lifted on or after the reminder day. The invoice becomes `NOTICE_DUE` with a `RETRY` [[Presentation notice]] (`BillingDebitStore.retry`), dated the first 15th at least 10 days after its e-mail, for the same amount. It is not counted among the three presentations and never leads to [[Transfer due]]; each one raises an alert copied to finances@. The Billing screen shows « Reporté au prochain prélèvement » until its e-mail leaves, then « Reporté au prélèvement du ».
`functional` `business`

### Presentation notice (avis de présentation)
The e-mail that announces the next [[Debit presentation]] or asks for a transfer after a failed debit (`billing_invoice_notices`, entity `BillingInvoiceNotice`, billing sprint F6): written in the same transaction as the invoice's transition (transactional outbox), kind `REFUSED` (Julian's e-mail 3), `REFUNDED` (4), `POSTPONED` (5), `TRANSFER` (6, after the postponement failed only: 6 B removed on 15/12/2026) or `RETRY` (V123: a failure caused by Qonto or by CommonLink, « prélèvement reporté », « pour une raison qui ne dépend pas de vous »; the [[Debit presentation]] is not counted, dated the first 15th at least 10 days after its e-mail, like a [[Postponement]]; no debit of its own when none was created). Sent by `BillingNoticeService` in the debit pass under a 10-minute lease, once the Qonto invoice (paid meanwhile → `PAID`) and the mandate (none in force → [[Transfer due]]) are re-read; its date is written before the e-mail and kept on a resend while it leaves 10 days. Once sent, the invoice is `SENT` again on that date (`notice_sent_at`; a mandate must be signed before that Paris day). It is the prior notification of that presentation.
`functional` `technical`

### Postponement (report au 15)
The 3rd [[Debit presentation]] of an invoice, on the first 15th at least 10 days after its [[Presentation notice]] (`BillingPeriod.postponementDateOf`), announced by Julian's e-mail 5 with the last day for an early transfer (`BillingPeriod.transferDeadlineOf`: the business day before the debit creation day) and, when one is announced the same day, the other invoice debited with it.
`functional`

### Transfer deadline (date limite du virement anticipé)
The last day an invoice postponed by e-mail 5 ([[Postponement]]) may still be paid by transfer before its debit is created at Qonto (`BillingPeriod.transferDeadlineOf`): the TARGET2 business day before the first day of the [[Debit creation window]] (8 March for a debit on 15 March). Until then the debit creation re-reads the Qonto invoice and creates nothing when it is paid; a transfer arriving later is handled by the [[Transfer re-read]] (debit canceled if still possible, otherwise the transfer is refunded by hand). Julian had proposed 10 March; he accepted 8 March on 17/12/2026, to review at the first real debit.
`functional` `business`

### Early transfer (« Régler plus tôt par virement »)
The block of the Billing screen that shows CommonLink's bank details (`BILLING_TRANSFER_IBAN`, `BILLING_TRANSFER_BIC`) and the invoice number as reference for an invoice postponed by e-mail 5, until the [[Transfer deadline]] that e-mail announces (`BillingInvoiceDisplay.earlyTransferDeadline`; Klem, 16/12/2026). Only for a `SENT`, not contested invoice whose last notice sent for its announced date is a `POSTPONED` one; a [[Retry presentation]] announces no transfer deadline. Distinct from « Régler par virement », shown for an invoice « À régler par virement » ([[Transfer due]]).
`functional`

### Transfer due (à régler par virement)
The status `TRANSFER_DUE` of a [[CommonLink monthly invoice]] that will not be debited any more (billing sprint F6), with the reason in `transfer_reason`: `POSTPONEMENT_FAILED` (the [[Postponement]] failed: e-mail 6 A, article 31 alert), `REFUND_WITHOUT_MANDATE` (refunded once the mandate ended: alert, no e-mail since e-mail 6 B was removed on 15/12/2026), `MANDATE_REVOKED` (rejected for MD01 or AC06, or moved by the [[Revocation effects]]: alert, then e-mail 7 — F6 bis), `NO_MANDATE_IN_FORCE` (no mandate for the next presentation: alert, no e-mail). Settled by the [[Transfer re-read]], or taken up on the next signed mandate ([[Due invoices on a new mandate]]).
`functional` `business`

### Suspension for non-payment (suspension pour impayé)
A curator's decision to suspend the donation collection of an association that does not pay its [[CommonLink monthly invoice]]s (billing sprint part 2, point 4, Julian's answers of 17/12/2026; table `billing_suspensions`, V124, V125; `BillingSuspensionService`, `/api/admin/associations/{id}/billing/suspension`). Allowed only while an invoice is [[Transfer due]] as the association reads it (a contested one does not count) and at least 15 days after the [[Formal notice]], whose date the curator enters; the card also shows since when each invoice is to pay by transfer (`billing_invoices.to_pay_by_transfer_since`). Same effects as the suspension after a revocation: donations refused, publication refused (`BILLING_SUSPENDED`), a paused campaign not put back online (neither by the association nor by an admin move to LIVE; not journaled), campaigns keep their status. The association reads a banner on its Billing screen and direct debit mandate tab and gets a [[Suspension notice]] at the suspension and at the lifting; never the word « impayé » nor the curator's reason. Lifted by hand by a curator (reason required, whatever is still due) or automatically by the debit pass once **nothing is due** (`BillingTransferDueReader.isDue`): no invoice to pay by transfer, and none taken up on a new mandate ([[Due invoices on a new mandate]]) and unpaid; a contested invoice, or one Qonto no longer holds as payable, does not count. A new mandate therefore does not lift it: alert `BILLING_MANDATE_SIGNED_WHILE_SUSPENDED`, the curator decides. Each suspension and lifting is written to the compliance audit log with its reason (`BILLING_SUSPENSION_DECIDED`, with the formal notice date; `BILLING_SUSPENSION_LIFTED`); rows are never deleted, at most one in force per association.
`functional` `business`

### Formal notice (préavis, article 31)
The message by which CommonLink warns an association, before a [[Suspension for non-payment]], that it has 15 days to pay. Sent by hand, outside the application, after the alert `BILLING_INVOICE_TRANSFER_DUE`. The curator enters the day it was sent when suspending (`billing_suspensions.formal_notice_sent_on`, V125): the API refuses a future day (`BILLING_FORMAL_NOTICE_IN_FUTURE`) and a suspension less than 15 calendar days later, Paris time (`BILLING_FORMAL_NOTICE_TOO_RECENT`; a notice of 1 March allows a suspension from 16 March). Declared, not proven: the application checks neither that it was sent nor that it follows the invoice becoming [[Transfer due]].
`functional` `business`

### Suspension notice (e-mail de suspension ou de levée)
An e-mail about a [[Suspension for non-payment]] (`billing_suspension_notices`, one per suspension and kind, V125), queued in the same transaction as the change and sent by `BillingSuspensionNoticeService` in the billing sweep, after the debit pass and independently of it: `SUSPENDED` (« La collecte de vos campagnes est suspendue »: formal notice date, suspension date, invoices due when it leaves) and `LIFTED` (« La collecte de vos campagnes reprend »). `SUSPENDED` is canceled when the suspension is already lifted; `LIFTED` when the suspension e-mail never left or the collection stays stopped for another reason (mandate revoked, association suspended by compliance, suspended again). Retried at each sweep until sent or canceled.
`functional` `technical`

### Transfer re-read (relecture d'un virement)
The debit-pass step that looks for the transfers paying an invoice still due (`BillingTransferWatcher`, billing sprint F6): each invoice `SENT`, `DEBITING`, `NOTICE_DUE`, `TRANSFER_DUE` or [[Settlement failed]] that CommonLink did not mark paid itself is re-read at Qonto at most once an hour (`qonto_checked_at`). Paid there → `PAID`; a scheduled debit is canceled at Qonto (`CANCELED`) when its collection is read canceled; a debit already sent to the bank raises `BILLING_DEBIT_TRANSFER_OVERLAP` (refund the transfer by hand once the debit arrived).
`functional` `technical`

### Invoice contestation (contestation d'une facture)
A curator's flag on an invoice still due (`contested_at`, `contested_by`, billing sprint F6), set and lifted from the « Factures CommonLink » card of the association (`/api/admin/associations/{id}/billing/invoices/{invoiceId}/contest` and `/resume`), with the day the association sent its message and, at the lifting, the answer given to it. Treated as a complaint (article 36, Julian, 17/12/2026); each one is kept in the [[Contest history]]. While set: no debit created, no reminder nor [[Presentation notice]] sent, a scheduled debit canceled at Qonto by the next pass (`SENT` again); a debit already sent to the bank goes on (alert). Lifted on or after the reminder day of the announced debit → presented again by a [[Retry presentation]] (`NOTICE_DUE`, alert), never [[Transfer due]]. An invoice paid meanwhile stays contested until the curator records the answer.
`functional` `business`

### Contest history (historique des contestations)
Every [[Invoice contestation]], one row each, never deleted (`billing_invoice_contests`, V125): day the association sent its message (`message_sent_on`, not in the future), recorded when and by whom, then lifted when and by whom with the answer given (500 characters at most; stored, never sent by the application). One in force at most per invoice. Shown to the curator under the invoice, with the two article 36 deadlines of the one in force: acknowledgement within 10 [[Working day (article 36)]]s, answer within 2 months, both from the day of the message; shown, never enforced nor alerted. Not in the compliance audit log (a complaint is not an AML/CFT control). An invoice contested before V125 has no row, and its answer is not kept.
`functional` `business`

### Working day (article 36) (jour ouvrable)
Monday to Saturday, the eleven French public holidays excluded (`BillingContestDeadlines`); the local holidays of Alsace-Moselle and of the overseas departments are ignored. Not a TARGET2 business day (« jour ouvré »: Monday to Friday, other holidays), which dates the debits and transfers.
`functional` `business`

### Direct debit mandate end reason (raison de fin du mandat de prélèvement)
Why a signed SEPA direct debit mandate ended (`direct_debit_mandates.end_reason`, enum `DirectDebitMandateEndReason`, billing sprint F6 bis, V121, V122): `REVOKED_BY_ASSOCIATION` (the "Révoquer" button), `CANCELED_OUTSIDE` (canceled at Qonto or at the bank, seen by a re-read), `REVOKED_BY_BANK` ([[Bank revocation]]), `REPLACED` ([[Direct debit mandate replacement]]). The intended reason is written in `end_reason_requested` **before** the cancellation call to Qonto, so that a webhook or the daily re-read applying `CANCELED` first keeps it; cleared when Qonto refuses. Only the first three are a revocation (`isRevocation`): collection suspended, revocation box in the tab, [[Revocation effects]]. `NULL` (mandates ended before F6 bis) suspends the collection as before but triggers no billing effect nor e-mail. No automatic end (Julian, 15/12/2026, option 2; `AUTOMATIC_END` withdrawn by V122): a mandate stays in force after the last campaign closure until the association revokes it.
`functional` `technical`

### Revocation effects (effets d'une révocation)
What the debit pass does once per revoked mandate (`BillingRevocationService`, `revocation_applied_at`, billing sprint F6 bis), only for an explicit revocation reason and only while no new mandate is signed: invoices not paid, not contested and not debited yet → [[Transfer due]] `MANDATE_REVOKED` (pending [[Presentation notice]] abandoned); a debit scheduled on that mandate is canceled at Qonto and its collection decides (canceled or none → transfer due); a debit already sent follows its outcome; then Julian's e-mail 7 is queued ([[Mandate notice]]) when a campaign is published or paused or an invoice remains due. A revocation by the button never has anything to move ([[Direct debit mandate revocation]] guard).
`functional` `business`

### Bank revocation (révocation par la banque)
A debit rejected for MD01 or AC06 (or Qonto group `no_mandate` without code), read as the bank's notice that the mandate is revoked (billing sprint F6 bis): the invoice is [[Transfer due]]; at the next debit pass, before any debit creation, the mandate debited — if still the one in force — is canceled at Qonto as `REVOKED_BY_BANK`, then the [[Revocation effects]] apply and e-mail 7 names the rejected invoice. Qonto refusing → alert (finances@ too), retried every pass while the mandate stays signed.
`functional` `business`

### Due invoices on a new mandate (reprise des factures dues sur un nouveau mandat)
At the debit pass after a mandate is signed (`BillingNewMandateStore.takeUp`, `due_announced_at`, billing sprint F6 bis), the association's invoices still due and not contested are taken up on it: [[Transfer due]] (any reason), [[Settlement failed]] for a missing or replaced mandate, `SENT` for a transfer for lack of a mandate, `SENT` or `NOTICE_DUE` announced on another mandate (account change, e-mail 3 asking for another account). Each becomes `NOTICE_DUE` at presentation 1 with `announced_mandate_id`; one [[Mandate notice]] (`SIGNED_WITH_DUE`) announces them all and fixes their date when it leaves (first 15th at least 10 days later, never before an invoice's due date); the debit is then created only on the announced mandate (`BillingDebitService.announcedFor`, also used by the reminder). An invoice waiting for an F6 [[Presentation notice]] keeps it. Under a [[Suspension for non-payment]], an invoice taken up counts as due until it is paid, whatever its status, and a whole cycle of three presentations starts again.
`functional` `business`

### Mandate notice (e-mail du mandat de prélèvement)
An e-mail about a SEPA direct debit mandate, queued by the debit pass (`direct_debit_mandate_notices`, one per mandate and kind, billing sprint F6 bis) and sent by `DirectDebitMandateNoticeService` under a lease, its content computed when it leaves: `REVOKED` = Julian's e-mail 7 (collection suspended, invoices to pay by transfer with our IBAN, rejected invoice for a [[Bank revocation]]; canceled when nothing is left to announce or a new mandate is signed); `SIGNED_WITH_DUE` = the signature e-mail of [[Due invoices on a new mandate]] (date, masked IBAN, RUM, invoices, total, ICS; text = a draft pending Julian's).
`functional` `technical`

### Invoice PDF (stored) (PDF de la facture conservé)
The PDF Qonto generated for a [[CommonLink monthly invoice]], read once its `attachment_id` exists (a few seconds after creation; until then the invoice waits for the next pass) and kept in `billing_invoice_documents` (one per invoice, never changed nor deleted), so that the [[Invoice e-mail]] and the Billing tab never call Qonto again (its download link expires after 30 minutes). Named `facture-<Qonto number>.pdf`.
`technical`

### Checkout Request / Checkout Session
The provider-neutral input and output of a donation payment. The **Checkout Request** carries what the public donation flow knows once the cap, the guest donor and the asset-freeze screening have passed (association, campaign, amount, public reference, widget, locale, source site); each **Payment Provider** turns it into its own payment (return URLs, description, metadata). The **Checkout Session** returns the prefixed provider reference stored on the pending donation and the provider-hosted page the donor is redirected to — never empty: a provider that returns no payment page fails before any donation is recorded.
`technical`

---

## D

### Direct debit mandate signature request
The trace CommonLink writes when an association asks to sign its SEPA direct debit mandate (the mandate under which CommonLink's invoices are debited from the association's account through Qonto; not the fiscal mandate). It is written before Qonto is called, so it exists before Qonto's signing page opens: the requesting user and their e-mail at that time, the signer's full name and role as declared, the place of signature as declared (Qonto's signing page does not ask for it; null on rows requested before V110), the "Je suis habilité(e)…" box (always ticked, the request is refused otherwise), the time and the client IP (`direct_debit_mandates`, status REQUESTED). The row also claims the association's single in-flight slot: a second request while the previous one is still being created at Qonto (less than 5 minutes) is refused (409 `SIGNATURE_ALREADY_IN_PROGRESS`); while a mandate awaits its signature, it is re-read at Qonto first and its link is given again for the same account, name, role and place, otherwise it is canceled at Qonto and replaced by a new mandate with a new trace. The trace is never modified nor deleted; what Qonto returns (mandate id, RUM, IBAN, signature date) is filled in afterwards. The signer's name and role are also kept on the association profile to pre-fill the next request.
`functional` `compliance`

### Disbursement (Paiement sortant)
A payment made by an association to a third-party provider (e.g., a supplier, contractor) from the funds raised. Each disbursement is tracked, documented, and certified on-chain to ensure full financial transparency. Visible in the "Paiements" tab of a live campaign.
`functional` `business`

### Discovery Grid
The public `/projets` page of the landing site, listing live campaigns. Filters (client-side, on the ≤ 60 campaigns returned by `GET /api/public/campaigns`): cause chips (« Plus » beyond 6, « Voir aussi » cross-links), geographic scope, and an optional proximity filter (see **Place of Action**).
`functional`

### Donation Journey
The 4-step derived timeline shown on the donor dashboard home for a single donation: **Don reçu**
(received, `Donation.confirmedAt`), **Crédité / inscrit au registre public** (recorded on-chain,
its `RECORD_DONATION` `OnchainJob` reaching `DONE`), **Utilisé pour des dépenses** (spent, per the
FIFO donation allocation), and **Bilan d'impact** (impact reported, once the campaign's
`CampaignStatus` reaches `COMPLETED`). Purely derived — no dedicated table, recomputed on each read
(`DonorDonationJourneyService`).
`functional` `technical`

### Donation Modal
The UI popup that opens when a user clicks "Donate" on an association's page. It includes donation type selection (one-time, monthly, re-donate), amount presets, custom amount input, anonymous toggle, payment method selection, gas estimate (for wallet), and confirmation button.
`functional`

### Donation Type
The frequency model of a donation: **One-time** (don unique), **Monthly** (mensuel, recurring), or **Re-donate** (redonner, repeat to the same campaign).
`functional`

### Donor
One of the two user types on CommonLink. A donor is an individual or entity that makes donations to association campaigns. Donors can track their impact, earn NFT badges, and appear on leaderboards.
`business` `functional`

### Donor Aggregate
A consolidated view of a single donor's activity within one campaign. Aggregates all confirmed transactions into: total amount donated, transaction count, and date of last donation. Anonymous donors (`DonorProfile.anonymous = true`) appear as "Anonyme" — identity is masked at the service layer, on-chain proof (`providerRef`) is always retained. Backed by `CampaignDonorDto` from `GET /api/campaigns/{campaignId}/donors` (`DonorAggregateService`, Step 6). The same response carries the Donors tab's « Don moyen » (`averageAmount`): the average **per donor** of these totals (sum of the campaign's confirmed donations / number of distinct donors, 2 decimals), computed in SQL on every donor of the campaign whatever the page, sort or name search, anonymous donors included. `GET /api/campaigns/{campaignId}/donors/export` returns every donor aggregate of the campaign as a CSV (all pages, no search, list sort; UTF-8 with BOM, `;`, « Anonyme » masking, last donation as a Europe/Paris day).
`functional` `technical`

### Donor Campaign Report
The donor-facing "bilan de campagne" page: the campaign's hero (name, emoji, status), the
requesting donor's own contribution (never a share of others'), three KPIs, milestones, the list of
confirmed payouts with the FIFO-allocated spend breakdown (prévu vs. **dépensé**, never "engagé" —
decision D4), and the on-chain registry banner. Not to be confused with `Campaign Report`, the
unrelated abuse-reporting feature ("Report this campaign"). Backed by
`DonorCampaignReportService.getReport`, gated by `DonorReadScope.assertHasDonatedTo`.
`functional` `technical`

### Dormant Connection
A Mollie connection that has been `NEEDS_DATA` for more than `app.mollie.connect.onboarding-sync.dormant-after-days` (7) days, measured from `onboarding_status_since`. The scheduled sweep of [[Mollie Status Sync]] polls it every hour instead of every 5 minutes. Only `NEEDS_DATA` can be dormant: an `IN_REVIEW` connection keeps the 5-minute cadence however long the review lasts. For rows that existed before V84, `onboarding_status_since` was backfilled from `connected_at`.
`technical` `integration`

### Donor Profile
The profile attached to a donor account. Contains: display name, avatar, and anonymity preference. Created automatically (empty) at registration.
`functional`

---

## E

### Email + Password Authentication
One of the three login methods. Users register with an email and a password (minimum 8 characters). The password is hashed with BCrypt before storage. Users who registered via Magic Link or Google have no password set — they can optionally set one later.
`functional` `security`

### Export profile (Format d'export personnalisé)
A custom export format saved by an association: a name (at most 100 characters, unique per association, case-insensitive), a file type (Excel, CSV with a required `;` or `,` separator, TSV) and an ordered list of at least one column, each mapping one exportable field, at most once (date, payment date, income or expense, signed amount, income amount, expense amount, label, donor or payee, tax receipt number, campaign, category, ledger code, ledger account label, proof reference, operation number) to a header the association names (at most 100 characters, unique case-insensitively). Deleting a profile never alters past exports. Two edits of the same profile never silently overwrite each other: a save carries the profile version the editor read, and a profile modified elsewhere since (another tab or user) is refused (`EXPORT_PROFILE_CONFLICT`), the editor then reloads the list. The association's default format (BasiCompta or one of its profiles) is remembered in the browser only.
`functional`

---

## F

### Fiat
Traditional government-issued currency (EUR in our case). On CommonLink, donors pay in euros — the platform is not a crypto payment system. The blockchain layer is used for certification, not for transferring funds.
`business` `blockchain`

### Funds availability (FundsState) — Mise à disposition des fonds
Where the money of a confirmed HelloAsso donation stands between HelloAsso and the association's bank account
(`helloasso_donation_funds.funds_state`): `AT_PROVIDER` (held by HelloAsso), `PAYOUT_PREPARING` (payout started),
`IN_TRANSIT` (paid out, within the **Settlement delay**), `AVAILABLE` (arrived: usable for payments,
`donations.funds_available_at` set), `WITHDRAWN` (refunded or contested, never usable). Mapped from HelloAsso's
`cashOutState` by `HelloAssoFundsStateMapper`; transitions never go back, except to `WITHDRAWN`. Mollie donations have
no such row: they are available at confirmation. See **Cash-out tracking**, **Campaign funds**.
`functional` `technical` `association`

### FIFO Donation Allocation
The engine that determines which available donations funded which confirmed payouts of a campaign.
Only donations whose funds reached the association's bank account (`funds_available_at` set) enter
it: every donation at confirmation, except HelloAsso donations, which stay out until HelloAsso pays
them out. Donations are sorted by (`funds_available_at`, `confirmedAt`, id) ascending, payouts by
`confirmedAt` ascending, and payouts consume donations
chronologically, oldest first, across all donors of the campaign combined — never per-donor. A
single payout may span several donations; a single donation may (partially) fund several payouts.
Computed on the fly (`DonationAllocationService`), not materialized. Feeds the "Part utilisée"
column of the donor's donation history and the traceability modal. The sort is total, so the
allocation is identical on every read. Only `CONFIRMED` payouts consume
donations ("used" means spent, never committed): a `PENDING` payout reserves its amount on the
association's available balance but takes no donation, so a payout confirmed while an older one
is still pending consumes the oldest donations. Payouts only join at the end. Donations almost
always do too: a HelloAsso donation always does (available when paid out), but a Mollie donation
confirmed late is dated, and made available, at the provider's payment time (see **Donation Date**)
and may sort before donations confirmed in between, shifting the allocation already shown for those.
See **Available balance**.
`functional` `technical`

### Flyway
A database migration tool that manages the evolution of the database schema through versioned SQL files (V1, V2, V3…). Ensures the database structure is consistent across all environments.
`technical`

---

## G

### Freeze Clearance (Levée de correspondance)
The effect of a compliance officer closing an asset-freeze alert as `FALSE_POSITIVE`: the (screened normalized name, register entry) pairs the alert screen displayed no longer block the next screening of the same subject, which journals `FREEZE_SCREENING_HIT_CLEARED` instead of raising a new alert (`FreezeClearanceService`). Applies to onboarding (association, representatives, beneficial owners) and to donations (scope: the donor profile, i.e. the e-mail address). Bounded by the `ALERT_CLOSED` journal entry; only the latest ruling counts (`SUSPICIOUS` afterwards cancels it); any uncovered pair re-blocks. For donors, an open donor freeze alert on the profile suspends every clearance.
`functional` `compliance`

### Guest Donor
A donor who makes a donation via the [[Donation Widget]] without having a CommonLink account. On form submission, `GuestDonorService.findOrCreateGuestDonor(email)` creates a `User` (role DONOR, `guest=true`, no usable password) and an associated `DonorProfile(anonymous=true)` — idempotent by email. The on-chain flow is identical to a registered donor: `DonationService.confirmDonation` derives a deterministic EVM wallet address via `DonorAddressGenerator.generate(donorProfile.id)` (HMAC-SHA256, no private key) and enqueues a `RECORD_DONATION` job. The fiscal identity (name, address) is captured in the donation form and stored as a snapshot on the `Donation` row — independent of `anonymousDisplay`, which only controls the public leaderboard.
`functional` `technical`

### Gel des avoirs (Asset Freeze)
A regulatory measure ordering the immediate blocking of all funds and economic resources belonging to or controlled by a designated person or entity. In France, the applicable measures are published by the **Direction générale du Trésor (DG Trésor)** in a consolidated national register, which integrates French national decisions, EU regulations, and UN Security Council resolutions. CommonLink queries this register via an internal screening service before entering into a relationship with an association or processing a donation.
`security` `business`

### Gas Fee
The small transaction cost for recording data on a blockchain network. On CommonLink, gas fees apply only when using a crypto wallet for payment (Polygon network). The estimated gas cost is displayed in the donation modal (e.g., ~€0.08).
`blockchain`

### Geographic Scope (Portée)
A campaign's reach, **always derived** from its Place of Action, never entered: commune or department → **locale**, whole of France → **nationale**, foreign country → **internationale** (`CampaignScope`). Used as a filter in the discovery grid; with the proximity filter on, national campaigns are shown in a « Partout en France » block and international ones are excluded.
`functional` `business`

### Goal-Budget Constraint
A business rule enforced in the campaign Info tab: the fundraising goal ("objectif de la collecte") cannot exceed the sum of all Revenue (Produits) lines in the campaign budget. Validation runs on save — if the goal exceeds `totalProduits`, the save is blocked and an inline error is shown. Ensures that the published fundraising target is always backed by a realistic revenue plan.
`functional` `business`

### Google OAuth
One of the three login methods. Users click "Continue with Google" → a popup opens → Google returns an identity token (idToken) → the backend verifies it and creates/links the account. No Google Client Secret is used on the frontend.
`functional` `security`

---

## I

### HelloAsso Connection (HelloAssoConnection)
The link between an association and its HelloAsso account in API keys mode: one row per association, created before the link so the association can be shown its notification URL (opaque token) while linking, then holding the organization slug, the `client_id` and the encrypted tokens. States: `NOT_LINKED`, `ACTIVE`, `BROKEN` (refresh token rejected, keys must be re-entered), `DISCONNECTED` (tokens erased, row and token kept). The `client_secret` is never stored. Kept when the association moves to another **Payment Provider**.
`technical`

### HelloAsso link attempt (Tentative de liaison HelloAsso)
One HelloAsso key check by an association, successful or not, recorded in the append-only `helloasso_link_attempts` table: outcome (`MATCHED`, `NAME_MISMATCH`, `RNA_MISMATCH`, `ORGANIZATION_ALREADY_LINKED`, `INVALID_KEYS`, `ORGANIZATION_UNRESOLVED`, `HELLOASSO_UNAVAILABLE`, `HELLOASSO_RATE_LIMITED`), what HelloAsso returned (organization slug, name, type, RNA), the RNA CommonLink knew at that moment and the masked client id — never the secret nor a token. An operational statistics journal, distinct from the compliance audit log; curators read it on the "Liaisons HelloAsso" admin screen (`/api/admin/helloasso/link-attempts`). No retention period set yet.
`technical` `functional`

### IBAN (International Bank Account Number)
Standardized unique identifier for a bank account at the international level (ISO 13616 standard). Composed of 2 country code letters, 2 check digits and the BBAN (Basic Bank Account Number), on a maximum of 34 characters. On CommonLink, beneficiary IBANs are validated via the mod-97 algorithm and can be verified via the VOP service.
`technical` `functional`

### INSEE Sirene
Official national directory of French businesses and establishments, managed by INSEE (National Institute of Statistics and Economic Studies). The Sirene 3.11 API allows you to search for an organization by its SIREN or SIRET and retrieve its legal information (name, address, NAF code, active/inactive status). Used by CommonLink for beneficiary selection.
`business` `technical`

### i18n (Internationalization)
The system that makes the entire UI available in multiple languages. CommonLink defaults to French (`fr`) with English (`en`) as a secondary language. All user-visible text is stored in translation files — zero hardcoded strings in the code.
`technical` `functional`

### Impact
The concrete, measurable outcomes of a campaign's milestones. Displayed as metrics in the donor dashboard (e.g., "5 school kits funded", "8 families heated"). Impact data links donations to real-world results.
`functional` `business`

### IPFS (InterPlanetary File System)
A decentralized file storage protocol. Used by CommonLink to anchor campaign final reports ("Rapport Certifié" badge). Files stored on IPFS are permanent and tamper-proof, complementing on-chain certification.
`blockchain` `technical`

---

## J

### JWT (JSON Web Token)
A digitally signed token that the backend issues upon successful authentication. Contains the user's ID, email, role, and expiration time. Sent with every API request as `Authorization: Bearer <token>`. Valid for 15 minutes.
`technical` `security`

---

## K

### Key check (HelloAsso)
The live check of the two HelloAsso API codes (client id, client secret) an association pastes on the "Relier" screen: once both are filled, the dashboard asks the server (`POST /api/association/helloasso/credentials/verify`, debounced, the previous request cancelled) whether HelloAsso accepts them and whether the organization they reach is the association verified on CommonLink. Outcomes: valid (the user still confirms "C'est bien nous"), invalid, another association (refused, nothing kept — the screen shows why: different RNA, or different name with both RNAs when CommonLink knows its own), organization already linked to another association (refused while another association's row holds it — active, broken or disconnected; that association frees it only by linking another organization) or HelloAsso unavailable. Every check reaching HelloAsso is recorded as a HelloAsso link attempt. The secret stays in the page's memory only and is erased after linking; the server re-checks everything when linking.
`technical` `compliance`

### KYC (Know Your Customer)
The identity verification process for associations. Involves validating the SIREN number through the Annuaire des Entreprises and confirming the RNA (Répertoire National des Associations) registration. Earning the "Organisation Vérifiée" badge proves KYC completion.
`business` `security`

---

## L

### Lieu de l'action — see **Place of Action**

### Leaderboard
A ranking of donors by total cumulative donations for a given association. Visible in the donor dashboard. Donors can opt out by enabling anonymous donations. The leaderboard encourages engagement through gamification.
`functional`

### Loi 1901
The French law governing non-profit associations. Only organizations registered under this legal framework (legal category 9220) can create an account on CommonLink.
`business`

---

## M

### Magic Link
A passwordless login method. The user enters their email → receives a link valid for 15 minutes → clicks it → is instantly authenticated. The link contains an opaque token whose SHA-256 hash is stored in the database. Each link can only be used once. Rate-limited to 3 requests per email per 10 minutes.
`functional` `security`

### Manual funds release (Déblocage manuel)
A curator makes HelloAsso donations `AVAILABLE` by hand when HelloAsso cannot tell that their payout arrived
(HelloAsso incident, payout shown in transit although received, HelloAsso link disconnected or broken — CEO decisions
Q4/Q5). Requires a reason, the association's bank statement line copied as text and a file of that single line (PDF,
JPEG, PNG ≤ 10 MB, sniffed), stored in `helloasso_funds_release_evidence` (retention undecided, Q8, no purge). Only
tracked, non-terminal donations of that association; one transaction, rows locked; journal
`HELLOASSO_FUNDS_MANUALLY_RELEASED` without the line nor the file. API only:
`POST /api/admin/associations/{id}/helloasso-funds/release` (`HelloAssoFundsReleaseService`). Not available for a
donation confirmed without a tracking row.
`functional` `compliance` `technical`

### Mandate re-read
Reading a SEPA direct debit mandate again at Qonto (`GET /v2/sepa/direct_debit_mandates/{id}`), its answer kept among the [[Qonto mandate responses]], then applied to CommonLink's row: the only way a mandate changes state after its creation. A Qonto webhook never changes a state itself: it only triggers a re-read, run after the webhook has been answered. States move forward only (a final state never moves, a signed mandate only ends), so a webhook received twice or a stale re-read changes nothing. A Qonto status not documented closes a mandate awaiting its signature (UNRECOGNISED) with a technical alert; a signed mandate read with a status it cannot move to (declined, awaiting signature, undocumented) stays APPROVED and raises the technical alert `QONTO_MANDATE_STATUS_UNRECOGNISED`. A signed mandate read canceled becomes CANCELED with its revocation date, which suspends the collection. A 404 from Qonto is not a step of a mandate's life (expired, declined and canceled mandates are still read): a mandate awaiting its signature is closed (UNRECOGNISED) and the next request creates a new one; a signed mandate keeps its status; a technical alert is raised either way.
`technical`

### Mandate reconciler
The scheduled job that re-reads at Qonto every SEPA direct debit mandate still awaiting its signature (every hour by default, `QONTO_MANDATE_RECONCILER_DELAY`), so that a signature is seen even when its webhook was lost (a re-read failing after the webhook was answered: Qonto never sends it again). It also closes a signature request stuck before reaching Qonto for more than 5 minutes, which would otherwise block the association's next request, and ends the replaced mandates. A second sweep re-reads every signed (APPROVED) mandate once a day by default (`QONTO_APPROVED_MANDATE_SWEEP_DELAY`), so that a mandate canceled directly at Qonto, outside CommonLink, is seen within one interval (Qonto sends no cancellation event). It does nothing while CommonLink's [[Qonto OAuth connection]] is not active, and decides nothing itself: every change goes through a [[Mandate re-read]]. It never runs in [[Qonto demo mode]].
`technical`

### Milestone (Palier)
A funding threshold within a campaign that unlocks a specific deliverable. Each milestone has a title, emoji, description, target amount, status, and sort order. Status (`MilestoneStatus`) can be: `LOCKED` (not yet funded), `CURRENT` (actively being targeted), or `REACHED` (funded). Milestones connect financial goals to measurable, concrete impact (e.g., "€5,000 → heating equipment for 8 families"). Managed via `POST /PUT /DELETE /api/association/campaigns/{id}/milestones`.
`functional` `business`

### MilestoneStatus
Enum for the progress state of a milestone: `LOCKED` (below target), `CURRENT` (the active milestone being tracked), `REACHED` (target met, with a `reachedAt` timestamp). Only one milestone should be `CURRENT` at a time.
`technical`

### Mock/simulation mode
A local-development mode for the blockchain layer. Activated by setting `onchain.mock: true` in `application.yml`. When active, `MockOnchainRegistry` replaces `OnchainRegistryClient` as the `OnchainRegistry` bean: every on-chain write call returns a synthetic `TransactionReceipt` (random tx hash, auto-incremented block number, status `0x1`) with no RPC call, no private key, and no network I/O. The outbox worker (`onchain_jobs`) drains normally — jobs move from `PENDING` to `DONE` — so the full flow can be exercised locally without a running blockchain node. When mock mode is on, `Web3jConfig` is also excluded from the context (`@ConditionalOnProperty(onchain.mock=false)`) — otherwise its signing-credential beans would be built from the empty `recorder-pk` / `curator-pk` prod defaults and abort startup with `Zero length BigInteger`; `@EnableScheduling` therefore lives in `SchedulingConfig`, not `Web3jConfig`. Temporarily accepted in production until the blockchain component is deployed: `application-prod.yml` sets `mock: true`, `OnchainMockGuard` only logs a WARN for the `prod` + `mock=true` combination (its fail-fast is commented out behind a TODO), and both matching tests (`OnchainMockGuardTest.throws when prod active and mock true`, `ProdConfigSecurityTest.onchain mock is disabled in prod`) are `@Disabled` until it goes live.
`technical` `onchain` `dx`

### Mollie Connect

- **`app.mollie.connect.mock`** — Full bypass. When `true`, `buildAuthorizationUrl` skips Mollie
  entirely and creates a local COMPLETED connection (no popup, no client-link). All-or-nothing;
  used to develop the app with no Mollie credentials at all.

- **`app.mollie.connect.allow-fake-completion`** — Narrow dev/staging escape hatch. When `true`,
  registers `MollieConnectMockController` (`POST /api/mollie/connect/dev/complete`), which flips an
  **already-existing** real connection to COMPLETED (`canReceivePayments`/`canReceiveSettlements`
  true, `state` ACTIVE) — as if Mollie had just validated the KYC. Unlike `mock`, it keeps the real
  OAuth popup + client-link / partner creation intact: you go through the genuine flow, then simulate
  only the final validation Mollie has no dashboard button for. Gated declaratively via
  `@ConditionalOnProperty` (same style as `MockOnchainRegistry`): in production the flag is `false`,
  the controller bean never exists, and the route returns **404**. The forced state is COMPLETED
  **with** `canReceivePayments`, i.e. a connection that collects: no [[Mollie Status Sync]] path
  ever re-polls such a connection, so the state is durable.

- **Mollie test mode** — In Mollie's sandbox, payment methods are active immediately even while KYC
  shows "pending"; card test payments work without a validated onboarding. There is no dashboard
  button to force KYC approval. Business-operations APIs (Settlements/Payouts/Balances) do NOT
  support test mode — the SEPA settlement → Monerium vIBAN leg cannot be validated in sandbox.
`technical` `integration` `association`

### Mollie Client Link
A Mollie API construct created via `POST /v2/client-links` authenticated with a Bearer Advanced access token carrying the `clients.write` permission (HTTP Basic is only valid on the `/oauth2/tokens` endpoints). It bundles account creation with pre-filled organization data (name, address, legal entity `fr-association`, owner contact, and the SIREN as `registrationNumber` — only when known: Mollie validates that field against the chamber-of-commerce registry, so the RNA identifier is never sent there) and OAuth authorization into a single popup URL. CommonLink appends `client_id`, `state`, `scope`, and `approval_prompt=force` query parameters before sending the user to the URL. On completion, Mollie redirects to the registered `redirect_uri` with `code` and `state`. A client link expires 30 days after creation.
`technical` `integration`

### Mollie Connect Token Lifecycle
The OAuth `access_token` is short-lived (`expires_in` = 3600s) and refreshed silently by `MollieConnectTokenManager` when within 60s of expiry, under a pessimistic write lock (guards against concurrent double-refresh → `invalid_grant`). Per Mollie's spec the **refresh token does not expire** — it only becomes invalid if the merchant revokes the app, or a re-authorization with `approval_prompt=force` revokes the prior grant. Each refresh **rotates** both tokens (new access + new refresh), and both are persisted. On a rejected refresh the connection is flipped to `BROKEN` (`MollieConnectionState`); the association profile page then shows a red badge + reconnect button (passive signal — no proactive notification). Both tokens are encrypted at rest via the shared [[Token Encryption Key]]. NB: donation payments currently authenticate with the single platform `MOLLIE_API_KEY`, **not** the per-association OAuth token — so a `BROKEN` connection today only stalls KYC status polling, not incoming donations. That changes if/when payments are routed through each association's Mollie account.
`technical` `integration` `association`

### Token Encryption Key
The `OAUTH_TOKEN_ENC_KEY` env var (property `app.oauth.token-enc-key`, base64, 32 bytes = AES-256), formerly `MOLLIE_TOKEN_ENC_KEY`. A **shared** key: `OAuthTokenConverter` encrypts the Mollie Connect and HelloAsso OAuth tokens at rest with it (AES-256-GCM). When unset the converter is a no-op (plaintext) — intended for dev/staging; under the prod profile a blank key is a startup failure. ⚠ Changing its value breaks decryption of every stored token of both providers (old rows throw → 500 on status read); a rotation requires a re-encryption migration. Renaming the env var while keeping its value needs no migration.
`technical` `security`

### Mollie Capabilities API
Beta Mollie API (`GET /v2/capabilities`) that replaced the deprecated `GET /v2/onboarding/me` for reading KYC/merchant status. Returns a list of `capability` objects at the organization level. Each has `name` ("payments", "settlements"), `status` (`unrequested` | `enabled` | `disabled` | `pending`), `statusReason` (`onboarding-information-needed` | `requirement-past-due` | null), and `requirements[]` (each with `id`, `status`, and `_links.dashboard` deep link). CommonLink maps this to `MollieOnboardingStatus`: payments `enabled` → COMPLETED; pending with action required → NEEDS_DATA; pending with no immediate action → IN_REVIEW. The dashboard URL comes from the first currently-due requirement's `_links.dashboard`. Status changes detected during polling fire a `MollieOnboardingStatusChangedEvent` for async email delivery.
`technical` `integration`

### Mollie Onboarding Status
The KYC approval state derived from the [[Mollie Capabilities API]]. Three values: `NEEDS_DATA` (action required — Mollie needs information or documents), `IN_REVIEW` (dossier submitted, Mollie reviewing), `COMPLETED` (merchant approved, payments enabled). CommonLink re-reads it through the three paths of [[Mollie Status Sync]] (throttled status read, scheduled sweep, forced refresh); a connection that already collects (COMPLETED **and** `canReceivePayments`) is never re-read. Stored as `MollieOnboardingStatus` enum in DB, together with `onboarding_status_since` (when the current status was first observed, see [[Dormant Connection]]) and `in_review_observed` (see [[Complement Requested]]) since V84.
`technical` `integration` `association`

### Mollie Hosted Onboarding
Mollie's own onboarding wizard, reached via the `_links.dashboard` deep link from the [[Mollie Capabilities API]] requirements array. It is the only way to complete KYC steps requiring human review (identity verification, UBO declaration, bank account verification). CommonLink stores the link on `MollieConnection.onboardingDashboardUrl` and exposes it as `dashboardUrl` in the KYC status DTO; the "Bank account" tab's onboarding flow opens it in a new window (`noopener`) to fill or resume the dossier. There is no redirect back to CommonLink; completion surfaces through [[Mollie Status Sync]] — the tab forces a refresh when the association comes back to it, and the scheduled sweep catches it without any visit.
`technical` `integration` `association`

### Mollie Status Sync
How CommonLink keeps `MollieConnection`'s onboarding fields current, since Mollie has no onboarding webhook. Three paths share one write method (`MollieOnboardingSnapshotWriter.writePolled`): (1) the **throttled status read** — `GET /api/mollie/connect/status` calls Mollie when the last sync is older than 5 minutes; (2) the **scheduled sweep** — `MollieOnboardingSyncExecutor`, ticking every minute, polls each due ACTIVE connection every 5 minutes, or every hour for a [[Dormant Connection]]; (3) the **forced refresh** — `POST /api/mollie/connect/status/refresh`, at most one Mollie call per association every 30 seconds (in-memory limit, per instance). A connection that collects (`COMPLETED && canReceivePayments`) is **never** re-polled by any path, and the writer refuses to overwrite one under its row lock (sprint 20, question Q1): consequently a validation lost on Mollie's side is **not detected** — an open gap, see `docs/legal/suivi-statut-prestataire-paiement.md`. BROKEN and mock connections are skipped. `app.mollie.connect.disable-onboarding-sync` is the single switch (true in local and staging, false in prod). A change of status or of `canReceivePayments` publishes `MollieOnboardingStatusChangedEvent` (transition emails only; nothing is journaled). The browser never calls Mollie: the Bank account tab re-reads CommonLink's status every 60 s and forces a refresh on return to the tab.
`technical` `integration` `association`

### Mollie Test Payment
A 0.01 € payment the association makes **itself, from its own Mollie account**, because Mollie requires a first transaction to fully approve an account (Mollie's written answer of 2026-10-09, not yet confirmed on a real dossier). Shown as step 4 of the Bank account onboarding flow. It is an **instruction, not a detected state**: CommonLink neither detects nor records it — the "I made my test payment" checkbox lives in browser state only and is lost on reload. Never described as free (transaction fees unknown).
`functional` `integration` `association`

### Monorepo
A single Git repository containing both the frontend (`app/`) and backend (`api/`) projects. Each project is fully autonomous — there is no build tool at the root level.
`technical`

---

## N

### NFT (Non-Fungible Token)
A unique digital token recorded on a blockchain. On CommonLink, NFTs are used exclusively as badges — non-transferable attestations of achievements. They are NOT speculative assets and cannot be resold.
`blockchain` `functional`

---

## O

### On-Chain
Recorded on a blockchain. When a donation is "certified on-chain," it means the proof of that donation is permanently and publicly stored in an immutable ledger. This is the core value proposition of CommonLink.
`blockchain`

### Opaque Token
A cryptographically random string (32 bytes, 64 hex characters) used for Magic Links and Refresh Tokens. The raw token is sent to the user; only its SHA-256 hash is stored in the database. This ensures that even if the database is compromised, tokens cannot be reused.
`security` `technical`

### Operation public reference
Opaque UUID identifying an accounting operation in exports ("N° d'opération"): `Donation.publicRef` for a donation, and an equivalent `publicRef` minted for each new campaign payment. Older records without one export an empty cell. Distinct from the Bridge transaction identifiers kept on the payment.
`technical` `functional`

---

## P

### Place of Action (Lieu de l'action)
Where a campaign acts: a French commune (INSEE code) or department, the whole of France, or a foreign country (ISO code; France and its overseas departments are entered as departments). Validated and resolved server-side against geo.api.gouv.fr — label and commune coordinates never come from the client. Pre-filled with the association's headquarters commune at campaign creation. Recommended, not required, to publish. Drives the derived Geographic Scope and the proximity filter (town or postal code typed by the visitor, no browser geolocation; radius 10/20/50/100 km, 20 by default; a department campaign matches when the visitor's commune is in that department).
`functional`

### Provided KYB documents
The KYB documents an association already gave CommonLink (statutes, RNA receipt, legal representative's ID), listed by id and type only (`GET /api/association/documents/kyb`) so it can re-download them and upload them itself to its payment provider (Mollie onboarding kit, HelloAsso "Retrouver mes fichiers"). Each download is journaled; CommonLink never sends a document to the provider.
`technical` `compliance`

### Proximity Filter — see **Place of Action**

### Payment Amount Guard (PaymentAmountGuard)
Last check before a paid payment confirms its donation, for every provider (Mollie, HelloAsso): the amount re-read at the provider must equal the donation's amount exactly. Otherwise the donation stays pending (no receipt, no on-chain proof), with a `PAYMENT_AMOUNT_MISMATCH` technical alert and one compliance journal entry per donation (expected amount, paid amount and their delta). For HelloAsso, a voluntary contribution to HelloAsso is not part of the paid amount (observed in sandbox, 2026-11-10); an order that does not match the payment that confirms a donation (another total, several lines, a line that is not the donation) is reported by a `HELLOASSO_ORDER_AMOUNT_DELTA` alert without blocking the confirmation.

### Donation Date (Donation.confirmedAt)
The date of a donation everywhere (fiscal receipt year, yearly filters, statistics): the payment time reported by the provider (HelloAsso `payments[].date`, Mollie `paidAt`) when plausible — not in the future, not before the donation was created, 5 minutes of clock skew tolerated — else the time of confirmation.

### Payment date (accounting export) (Date de paiement)
Europe/Paris day the money of an accounting operation reached or left the association's account, exported next to the operation date (`Date d'opération`) in the [[BasiCompta]] file and available as a column of an [[Export profile]]. For a HelloAsso donation: HelloAsso's payout date (`helloasso_donation_funds.cash_out_date`), else the day the payout was first observed (`cashed_out_seen_at`), else the day the funds became available (`Donation.fundsAvailableAt`, e.g. a curator release on a bank statement line). For any other donation and for a campaign payment it equals the operation date (money on the account at confirmation; a payment is confirmed once Bridge executed it). A donation without payment date is not an accounting operation yet (see [[Accounting export (Export comptable)]]).

### Payment Method
The means by which a donor completes a donation. Supported methods: **Card** (Visa/Mastercard), **SEPA transfer** (instant bank transfer), **Crypto Wallet** (Polygon/USDC), and **Apple Pay**.
`functional`

### Mode de versement (Payment Method on the Receipt)
The line on the fiscal receipt stating how the donor actually paid. The provider's method code is captured when the payment is confirmed (`donations.payment_method`) and mapped to a French label — _Carte bancaire_, _Virement bancaire_, _Prélèvement SEPA_, _Virement bancaire en ligne_. An unrecognised provider code is printed verbatim rather than forced into a category, and a donation confirmed without a provider payload prints _Non précisé_. Previously the receipt printed the list of accepted methods, which was false for every individual donation. See `docs/legal/E5-recu-fiscal-mentions.md`.
`functional` `business`

### Payment Provider (PaymentProvider)
The payment service provider (PSP) that collects donations on an association's behalf — **Mollie** today, **HelloAsso** planned. CommonLink never holds funds and takes no fee, whichever the provider. In the code, `PaymentProvider` is the port between the donation domain and a provider: readiness check, link status, checkout creation, payment re-read. Every donation's provider reference starts with the provider's prefix (`mollie:`, `helloasso:`).
`technical` `business`

### Payment Provider Change
A curator (or admin) moving an association to another **Payment Provider** from its back-office dossier, with a mandatory reason (at most 500 characters). Only new payments are affected: the previous provider's connection is kept and payments already in flight stay with the provider that took them. Each effective change is written to the compliance journal (`PAYMENT_PROVIDER_CHANGED`: from, to, reason, curator) and emailed to the association without the reason; choosing the current provider changes nothing. New associations get HelloAsso by default; Mollie is set this way on an association's specific request.
`functional` `compliance`

### Payment Provider Registry (PaymentProviderRegistry)
The component that picks the **Payment Provider** to use: by association for new payments and collection gates, by reference prefix for payments already in flight. In-flight payments always follow their prefix, never the association's current provider, so a donation started before a provider change is still settled by the provider that took it.
`technical`

### Provider Readiness (ProviderReadiness)
Whether an association can collect donations through its **Payment Provider**: `NOT_CONNECTED` (no account linked), `BROKEN` (link revoked, must re-link), `PENDING` (provider verification under way) or `READY`. Every collection gate (campaign publication, widget, landing page, checkout) reads it. Computed from stored data only — never by calling the provider — because public pages read it on every view.
`technical` `functional`

### Polygon
A Layer 2 blockchain network used by CommonLink for on-chain certifications and wallet-based donations. Polygon offers low gas fees (~€0.08 per transaction) and fast confirmation times, making it suitable for micro-certifications.
`blockchain` `technical`

### Post-Publish Locking
The behavior where certain campaign editor tabs become read-only once a campaign transitions from `DRAFT` to `LIVE`. Tabs marked `postPublish: false` are hidden or disabled after publishing to protect data integrity (e.g., Info fields that affect the smart contract). Tabs marked `postPublish: true` (Donors, Transactions, Reporting) only become accessible after publishing. The lock state is derived from `campaign.status === 'LIVE' || campaign.status === 'ENDED'`.
`functional` `technical`

### ProblemDetail (RFC 9457)
The standardized error response format used by the API. Every error includes a type, title, status code, detail message, and optionally a machine-readable code (e.g., `PASSWORD_NOT_SET`, `TOKEN_EXPIRED`) to help the frontend display the right message.
`technical`

### Progress Bar
The visual indicator showing how much of a campaign's goal has been reached. Live campaigns show an animated gradient bar (green to cyan). The bar appears both on association cards in the discovery grid and in campaign detail views.
`functional`

### Public Campaign Directory (Annuaire des projets)
The `/projets` page of the marketing landing page, listing every campaign currently open to donations as a card (association, category, name, raised vs. goal, milestone count). Served by the unauthenticated `GET /api/public/campaigns`, which applies the same eligibility rule as a single campaign landing page — association not `SUSPENDED`, widget token issued, campaign `LIVE` and designated as the widget destination — so a listed campaign always has a donation page that answers. Donating is not possible from the directory itself: each card links out to `/lp/{widgetToken}`, which carries the mandatory public-collection notice. See `docs/legal/notice-collecte-publique-mentions-obligatoires.md`, §6.
`functional` `business`

### Public Page (Espace public)
A customizable, publicly visible page for each association. Showcases campaigns, milestones, impact metrics, budget transparency, badges, and payment history. Associations can toggle section visibility and customize their tagline.
`functional` `business`

### Payment proof (Justificatif)
Optional supporting document attached by the association to a campaign payment: a document date, a reference (e.g. an invoice number) and a file (PDF, JPG or PNG, 10 MB max). Every field is optional and CommonLink does not verify its content. One proof per payment, accepted whatever the payment status (pending, executed, failed, cancelled). It can be chosen in the issuance form before the payment is issued (kept in the form, sent right after the payment is issued, still pending, and before the redirection to the bank; if that upload fails the payment still goes on and the association is told to add the proof from the journal), and edited from the campaign's payment journal (every status) and from the "Données" tab of the Comptabilité page. Accounting exports only contain executed payments, so a proof is exported once its payment is executed; an export can bundle the files in a .zip, named by reference.
`functional` `business`

---

## Q

### Qonto OAuth connection
The single OAuth 2.0 connection of CommonLink's own Qonto organization (Qonto is the bank that presents CommonLink's SEPA direct debits). A curator creates it once from the curator space ("Connecter Qonto", page `/admin/qonto`, role CURATOR only): the browser opens Qonto's authorization page, Qonto comes back to the public callback `/api/public/webhooks/qonto`, which exchanges the code for a token pair, then reads the authorized organization (`GET /v2/organization`) and refuses any organization whose id differs from `QONTO_EXPECTED_ORGANIZATION_ID` (required in staging and prod; nothing is stored on refusal, and the received id is shown to the curator, never written to the application logs; it reaches the curator page in the redirect's query string). The connected organization's id and legal name are stored with the connection and shown in the curator space. The access token lasts 1 hour; the refresh token lasts 90 days and is single use (replaced on every refresh), so it is renewed at least weekly by a scheduled job. Tokens are stored encrypted (`qonto_connections`, one row at most). If Qonto rejects the refresh token, the connection becomes BROKEN and a curator must connect again. Required because Qonto exposes SEPA mandates and webhooks to OAuth only, not to an API key.
`technical` `security`

### Qonto client
An association as a client of CommonLink in CommonLink's Qonto organization (at creation, `POST /v2/clients`: name, e-mail, SIREN when it has one, never the RNA identifier; locale `fr`), created once, the first time the association asks to sign its SEPA direct debit mandate, and kept on its profile (`association_profiles.qonto_client_id`, unique). A Qonto mandate always belongs to a Qonto client; before creating one, CommonLink reads the client's mandates at Qonto to take over a mandate awaiting its signature that it lost track of. When Qonto refuses the mandate because the client was deleted there (HTTP 422 `not_found`, confirmed by a 404 on the client), CommonLink creates the client again, replaces the stored id, asks for the mandate once more and raises the technical alert `QONTO_CLIENT_RECREATED`.
Before each invoice, the client is to be completed from the profile of the day by `QontoBillingClientService` (billing sprint F2; called by [[Invoice issuance]], F4, as its last condition), since Qonto refuses an invoice whose client lacks a billing address or a `tax_identification_number`: name, contact e-mail, locale, currency `EUR`, billing address (street without the trailing postal code and city, city, postal code, country `FR`) and `tax_identification_number` = the SIREN, otherwise the RNA. The SIREN is the profile's; failing that (billing sprint F2 bis), the one of the association's curator registry pre-check, chosen as for the Mollie onboarding context: the check frozen at the curator's decision (`decision_registry_check_id`), otherwise the most recent one. Only that check is read (a decision check without a valid SIREN does not fall through to a more recent one), at each call, and its SIREN is never written to the profile; a value that is not 9 digits counts as absent. With a SIREN, a second update sets the E-invoicing address to that same SIREN; without one, the address is erased. `vat_number` is never sent. An incomplete or too long address (street over 250 characters, city over 50) sends nothing. Nothing is stored on CommonLink's side.
`technical`

### E-invoicing address (Qonto client)
The `e_invoicing_address` of a Qonto client: where Qonto sends an electronic invoice on the e-invoicing network (Annuaire, Peppol). CommonLink sets it to the association's SIREN (format `siren`) when it knows one (the profile's, otherwise the curator registry pre-check's: the decision's, else the most recent), and erases it otherwise. Qonto answers `e_invoicing_reachable`, computed from this address only (not from `tax_identification_number`): the invoice goes by the network when it is true, as a PDF by e-mail otherwise. A refused address does not block the rest of the client update and raises the technical alert `QONTO_E_INVOICING_ADDRESS_REFUSED`. In demo mode, reachable is true once an address is set, except the reserved `000000000` (kept, unreachable).
`technical`

### Qonto webhook subscription
The subscription that tells Qonto where to post its events (`callback_url` = `QONTO_WEBHOOK_URL`), created through the API right after a successful [[Qonto OAuth connection]]. Run 1 subscribes to `v1/sepa-direct-debit-mandates` only. CommonLink generates the signing secret itself and stores it encrypted before the creation call, because Qonto returns the secret only once. A subscription for the same URL whose secret CommonLink does not hold is deleted and replaced.
`technical` `security`

### Qonto webhook signature
The `X-Qonto-Signature` header (`t=<timestamp>,v1=<signature>`) on every Qonto webhook: an HMAC-SHA256, in lowercase hex, of `<timestamp>.<raw body>` keyed with the [[Qonto webhook subscription]] secret. The verifier refuses a missing or wrong signature, and any webhook received while no secret is stored. The timestamp is not compared with the clock: there is no replay window (a replayed genuine webhook only triggers one more re-read). The receiver (`/api/public/webhooks/qonto/events`) answers 401 to a rejected webhook and reads nothing; a valid mandate webhook of one of CommonLink's mandates is kept as received among the [[Qonto mandate responses]], answered 200 at once (Qonto waits 1 second, then retries for several days), and only triggers a [[Mandate re-read]], never a state change from its body. A webhook of another type or about a mandate CommonLink does not know is ignored without being kept.
`technical` `security`

### Qonto demo mode
`QONTO_MOCK=true` (`app.qonto.mock`): the application never calls Qonto and simulates its answers (authorization, tokens, webhook subscription), so the Qonto journeys run locally and in tests without the sandbox. Clients and SEPA direct debit mandates are kept in memory for the run: a demo mandate's signing link opens a demo endpoint (`/api/public/dev/qonto/mandates/{id}/sign`) that signs it and delivers the `accepted` webhook through the same path as a real one; after a restart the demo mandates are unknown (404): a pending one is closed, with an alert, at the association's next request (the [[Mandate reconciler]] does not run in demo mode). Billing calls are simulated the same way: one receiving account, `unpaid` invoices numbered `DEMO-<year>-NNNN` whose PDF is generated on the spot, and one-off direct debits on an approved demo mandate, whose bank answer a test plays on the collection; its refusals include those the Qonto sandbox answered (unknown client, issue date after today, canceled mandate, unknown direct debit, second cancellation); the others are assumed. Forbidden under the `prod` profile (startup refused) and pinned to false in the production configuration.
`technical`

### Qonto receiving account
CommonLink's own Qonto bank account that is paid by the associations: the account a [[Qonto one-off direct debit]] credits (`bank_account_id`) and whose IBAN and BIC are printed on CommonLink's invoices as the transfer details. It is declared by its Qonto id (`QONTO_BANK_ACCOUNT_ID`, required in staging and prod, startup refused otherwise; blank locally = the account Qonto marks `main`), and its IBAN and BIC are read at Qonto for that same id, so the invoice and the debit can never name two different accounts. An account that is closed, held at another bank or not in euros is not usable (no receiving account is returned; what billing does then belongs to the later sub-sprints). This IBAN is CommonLink's, the only one ever shown in full.
`technical` `business`

### Qonto one-off direct debit
A Qonto SEPA direct debit subscription with `schedule_type: one_off` (`POST /v2/sepa/direct_debit_subscriptions`): one debit of a given amount, on a given date, from an association's account under its approved mandate, credited to the [[Qonto receiving account]]. Its `reference` (the remittance information the association's bank shows) is the invoice number; `notify_client` is always false, CommonLink sends its own e-mails. Statuses: `scheduled`, `in_progress`, `completed`, `canceled` (and `pending_mandate_signature`, never used by CommonLink). It can be canceled until the debit has been sent to the bank. Qonto lists it by status only (no filter by reference or client): after an uncertain creation, it is found among the active ones by reference, mandate and date (`QontoGateway.findSubscriptions`), never re-created blindly. A canceled mandate is refused (HTTP 400 `invalid`, nothing created; a mandate awaiting signature was not tried, Qonto's documentation shows the debit then waits in `pending_mandate_signature`); a cancellation also cancels its collection not yet presented (reason `user_requested`).
`technical` `business`

### Qonto direct debit collection
The debit actually presented to the association's bank for a [[Qonto one-off direct debit]] (`direct_debit_collections`, read only). Its status is fine grained (`pending`, `on_hold`, `completed`, `declined`, `rejected`, `canceled`, `returned`, `refunded`); when it fails, `status_reason_group` gives a stable reason (`insufficient_funds`, `no_mandate`, `account_closed`…) beside the free text and the ISO 20022 code.
`technical` `business`

### Uncertain outcome (Qonto write)
What a call that writes at Qonto (creating an invoice or a [[Qonto one-off direct debit]], canceling one, marking an invoice paid) means when it ends without a clear answer: a timeout, a network error, a 429 or 5xx, or a 2xx answer CommonLink cannot read (`QontoUnavailableException`). Qonto may have done it. Before any new attempt, CommonLink looks the object up at Qonto: an invoice by client and billed period (`findInvoicesForPeriod`, Qonto filters invoices by neither client nor number), a direct debit by reference, mandate and date among the active ones (`findSubscriptions`), anything else by re-reading it. Never a blind retry, which could bill or debit twice. A refusal (400, 403, 404, 409, 412, 422: `QontoRequestRefusedException`) is not uncertain: nothing was done. Qonto itself does not refuse a second invoice for the same client and period (seen in the sandbox): the search is what prevents billing twice.
`technical` `business`

### Direct debit mandate lapse
A signed SEPA direct debit mandate lapses after 36 months without a debit, counted from the last debit presented under it (even rejected or refunded: `last_debit_presented_at`, written by the [[Billing debit]] follow-up once Qonto shows the collection presented to the bank, never moved back; a lapsed mandate is not used for a debit), else from its signature date; the last debit date is read in Paris time, the signature date in UTC. Computed, never stored: the mandate stays `APPROVED`, nothing is sent to Qonto. A lapsed mandate blocks the next campaign publication (refusal `DIRECT_DEBIT_MANDATE_MISSING`), never a collection in progress; it is replaced through a [[Direct debit mandate replacement]]. See `DirectDebitMandateStandingService`.
`functional` `compliance`

### Direct debit mandate replacement
A new SEPA direct debit mandate signed while the association already has one (account change, lapsed mandate): `POST /api/association/direct-debit-mandate/replacement`, same rules and trace as a first signature. The signed mandate stays in force until the new one is signed; in the transaction that makes the new one `APPROVED`, the previous one becomes `REPLACED` (`revoked_at` set; at most one `APPROVED` mandate per association), then it is canceled at Qonto after the commit, and its re-read moves it to `CANCELED`. A failed cancellation is retried by the mandate reconciler every hour.
`functional` `technical`

### Direct debit mandate revocation
The association's withdrawal of its SEPA direct debit mandate (`POST /api/association/direct-debit-mandate/revocation`): the mandate awaiting its signature, then the signed one, are canceled at Qonto (refused while a debit is being processed: 422 `MANDATE_NOT_CANCELABLE`). Donation collection is then suspended until a new mandate is signed, and the next publication requires one. Invoices already issued stay due and are paid by transfer (sprint decision 17): an invoice whose [[Invoice e-mail]] leaves after the revocation asks for a transfer. Billing sprint F6 bis: while a signed mandate is in force, the revocation is refused (409 `REVOCATION_BLOCKED_BY_CAMPAIGN` / `REVOCATION_BLOCKED_BY_INVOICE`, button replaced by the grey line « Révocation possible quand aucune campagne n'est publiée ou en pause et qu'aucune facture n'est due. » through `revocable`) as long as a campaign is published, paused or waiting for a revert to draft, an invoice is not paid or a donation is still to bill; the end is recorded as `REVOKED_BY_ASSOCIATION` ([[Direct debit mandate end reason]]); a revocation from elsewhere (bank, Qonto) triggers the [[Revocation effects]] and e-mail 7. Not the [[Direct debit mandate lapse]], which never suspends a collection. Nothing else ends a signed mandate: it stays in force after the last campaign closure (no automatic end, Julian 15/12/2026); a draft campaign never blocks the revocation.
`functional` `compliance`

### Direct debit mandate signature resume
"Reprendre la signature" in the "Mandat de prélèvement" tab (`POST /api/association/direct-debit-mandate/signature/resume`, no body): reopens Qonto's signing page of the mandate awaiting its signature, after the association closed it or came back later. It never creates a mandate nor a [[Direct debit mandate signature request]]: the pending mandate is re-read at Qonto first, and its link is given only while Qonto still offers it. Otherwise the answer is 409: `MANDATE_ALREADY_ACTIVE` (signed meanwhile), `SIGNATURE_ALREADY_IN_PROGRESS` (request still reaching Qonto), or `SIGNATURE_LINK_EXPIRED` (no mandate awaiting its signature, a request stuck before reaching Qonto for more than 5 minutes, or a mandate Qonto reports expired, declined, canceled or no longer knows: the pending mandate is closed by its re-read); on the last one the tab reopens the signer form, pre-filled, for a new request.
`functional` `technical`

### Direct debit mandate document
The PDF CommonLink produces for a signed SEPA direct debit mandate (`direct_debit_mandate_documents`), and the copy e-mail that carries it. It is CommonLink's own document, not the text signed on Qonto's page: built from the signature request trace (signer, role, place, "Je suis habilité(e)…" box, request time) and from what Qonto returns (RUM, signature date, `client_id`, IBAN shown masked: first and last 4 characters), with the creditor's name, address and ICS (`app.sepa-creditor`) and the trade register in the footer. Produced once, in the same transaction that records the signature, never regenerated nor deleted; the download serves the stored bytes of the mandate the tab shows: the active one, or, while collection is suspended after a [[Direct debit mandate revocation]], the last one signed. The copy e-mail goes once, after that transaction, to the signer's account e-mail and to the association's contact e-mail if different; a failed send is not retried (technical alert), the PDF stays downloadable.
`technical` `compliance`

### Qonto mandate responses
Every raw Qonto response about a direct debit mandate (creation, re-read, cancellation, webhook), kept byte for byte with its HTTP status and reception time (`qonto_mandate_responses`), as the link to the original data for recovery and verification. Stored in its own transaction, so the evidence survives when the processing that follows fails. Never modified nor deleted. The bodies contain the association's IBAN and, while the mandate awaits its signature, the bearer `sign_url`: like the mandate's IBAN, they are encrypted at rest with the compliance key (`ComplianceCryptoConverter`, audit 2026-12-06 M2; plaintext only where `COMPLIANCE_ENCRYPTION_KEY` is unset, never in prod) and decrypted byte for byte. Never logged.
`technical` `compliance`

---

## R

### Registre national des gels d'avoirs (DG Trésor register)
The authoritative French register of all persons and entities subject to an asset-freeze measure. Published by the Direction générale du Trésor in XML format via a public API. CommonLink uses this register as its **sole screening source** for asset-freeze compliance — it already consolidates French, EU (CFSP), and UN sanctions applicable in France, so no additional source needs to be ingested separately. The register is downloaded in full on each ingestion; entries absent from a new publication are removed from the internal table (the measure has been lifted). A doubtful publication never removes a measure: it is refused when empty, undated, older than the stored register, dated in the future or removing more than 10 % of it, and applied without any removal when some entries are unreadable.
`security` `business`

### Rate Limiting
A security mechanism that restricts the number of certain actions within a time window. Example: a maximum of 3 Magic Link requests per email per 10 minutes. Returns HTTP 429 with a `Retry-After` header.
`security` `technical`

### Receipt prerequisites (Préalables du reçu fiscal)
The three elements without which no fiscal receipt can be issued for an association (`ReceiptPrerequisite`): `SIGNATURE` (a saved **Receipt signature**), `LEGAL_OBJECT` (the association's purpose, `legalObject`) and `HEAD_OFFICE_ADDRESS` (`addressLine1`, `postalCode` and `city` all filled). Computed in one place (`ReceiptPrerequisiteService`) and exposed to the frontend as `MandateStateDto.receiptPrerequisitesMissing` (empty = ready). While any is missing: the fiscal mandate cannot be signed (422); with an active mandate, donation collection is suspended (widget, landing and checkout refuse with `COLLECTION_UNAVAILABLE`) and campaign publication is refused (`RECEIPT_PREREQUISITES_MISSING`); as a last resort `ReceiptService.generate` refuses to issue the receipt. Decided by management on 2026-11-23 (see `docs/legal/E5-recu-fiscal-mentions.md` §11).
`functional` `association` `compliance`

### Receipt signature (Signature des reçus)
The image printed in the "Signature" box of every fiscal receipt (Cerfa 11580) an association issues. An **image signature, not an electronic signature in the eIDAS sense**: it reproduces the authorised signer's handwriting on the PDF, next to the signer's name and role in plain text. Two modes (`SignatureMode`): `UPLOAD` (PNG or JPEG imported) and `DRAWN` (drawn on screen, PNG); a name typed in a handwriting font is not accepted (withdrawn 2026-11-23). Stored one row per association in `association_signature` (V98), apart from `association_profiles` so the profile never loads the bytes; checked on its bytes (PNG/JPEG only, ≤ 200 KB, ≤ 1200×600 px, decodable). Written only through `PUT /api/association/me/signatory`, together with the **Signatory attestation**. One of the **Receipt prerequisites**: no receipt is issued without it. Receipts already issued never change (their PDF is stored once). See `docs/legal/E5-recu-fiscal-mentions.md` §10 and §11.
`functional` `association` `technical`

### Refresh Token
A long-lived credential (valid 30 days) stored in memory on the client side. Used to obtain a new Access Token without requiring the user to log in again. The raw token is held by the client; only its SHA-256 hash is stored in the database. Can be revoked (e.g., on logout).
`technical` `security`

### Reporting
The association-facing analytics section. Includes three tabs: **Impact report** (milestones, concrete outcomes), **Budget realized vs planned** (actual spending vs. forecast), and **Payment journal** (full disbursement history with dates, recipients, and amounts).
`functional` `business`

### RGPD (GDPR)
The European General Data Protection Regulation. CommonLink processes personal data in compliance with RGPD: minimal data collection, secure storage, no data sold to third parties.
`business` `security`

### Risk Level (Niveau de risque LCB-FT)
The AML/CFT (LCB-FT) risk classification assigned to an association or a donation. Three levels: **LOW** (simplified due diligence may apply), **STANDARD** (baseline due diligence, default for all new records), **HIGH** (enhanced due diligence required). The mapping from a level to the corresponding due-diligence measures is defined in a separate, versioned classification document — not in code. The level is stored alongside the version of that document in force at assessment time (`riskClassificationVersion`), so that a past assessment remains interpretable after the document is revised. On donations, the level is an immutable snapshot of the risk at the time of the donation, independent of any later reassessments of the association.
`security` `business`

### RNA (Répertoire National des Associations)
The official French registry of associations. Used in conjunction with the SIREN to verify the legal identity and legitimacy of an association during KYC. The Recherche d'entreprises registry exposes an entity's RNA under `complements.identifiant_association`, not at the root of the entry (misread until 2026-11-26). An RNA can be the identifier of a single association profile: a second sign-up with the same RNA is refused (`RNA_ALREADY_REGISTERED`) — software only, and blind to a profile whose identifier stayed its SIREN.
`business`

### Resolved RNA (RNA retrouvé)
The RNA the server looks up from a SIREN when an association signs up with its SIREN: Recherche d'entreprises, exact SIREN match only, value shaped like a RNA, 2-second timeout, best effort (any failure keeps the SIREN). When found it becomes the profile's `identifier`, the SIREN staying in `siren`. Never taken from the browser, and never a verification — the curator registry pre-check still is. Existing profiles are not modified.
`technical` `business`

### Role
A user's type on the platform. Set at registration and determines the dashboard layout, available features, and profile structure. Cannot be changed after account creation.

| Role | Spring authority | On-chain actions | Notes |
|---|---|---|---|
| `DONOR` | `ROLE_DONOR` | — | Browses campaigns, makes donations |
| `ASSOCIATION` | `ROLE_ASSOCIATION` | — | Creates and manages campaigns |
| `CURATOR` | `ROLE_CURATOR` | verify/revoke/restore association; pause/unpause/cancel/complete/revert campaign | Platform moderator; accesses `/api/admin/onchain/**` |
| `ADMIN` | `ROLE_ADMIN` | same as CURATOR | Super-admin; `ADMIN` is not a `UserRole` enum value — granted by external identity provider |
| SYSTEM | — | createCampaign, publishCampaign, recordDonation, markMilestoneReached, updateCampaignBudget | Backend service itself; never exposed over HTTP |

`functional` `technical`

---

## S

### SEPA direct debit mandate
The authorisation an association gives CommonLink to debit its bank account for CommonLink's invoices, under the SEPA Core scheme (the only one Qonto offers: the association can have a debit refunded by its bank within 8 weeks without reason, and dispute an unauthorised one within 13 months). Recurrent, identified by its [[Unique Mandate Reference (RUM)]] and CommonLink's [[SEPA Creditor Identifier (ICS)]]. Signed on Qonto's page from the "Mandat de prélèvement" settings tab, after a [[Direct debit mandate signature request]]; one signed mandate at most per association (`direct_debit_mandates`). Required for every publication of a draft campaign (refusal `DIRECT_DEBIT_MANDATE_MISSING`; an admin move to LIVE is allowed from PAUSED only, never on a draft; resuming a paused campaign, by the association or an admin, only checks that the collection is not suspended, by a revocation or for non-payment, without journaling: a lapsed mandate does not block them); see [[Direct debit mandate lapse]], [[Direct debit mandate replacement]], [[Direct debit mandate revocation]]. Not the fiscal mandate ("Mandat fiscal"), which lets CommonLink issue tax receipts on the association's behalf. Monthly invoices are calculated and issued at Qonto ([[CommonLink monthly invoice]], [[Invoice issuance]]); they are not yet debited (run 2).
`functional` `compliance`

### SEPA Creditor Identifier (ICS)
The identifier of a creditor in the SEPA direct debit scheme (Identifiant Créancier SEPA). CommonLink's is `FR77ZZZ8B4614`, obtained through Qonto, which presents CommonLink's direct debits. With the RUM it identifies a mandate uniquely; it stays with the creditor even when the bank changes. Configured in `app.sepa-creditor.ics` and printed on every [[Direct debit mandate document]].
`compliance`

### SEPA Transfer
A bank transfer payment method available in the donation modal. Uses the SEPA (Single Euro Payments Area) instant transfer protocol, typically processed within 1–2 business days.
`functional`

### Screening Correspondence (Correspondance de criblage)
One recorded pairing between a screened name and an entry of the national asset-freeze register, stored in `freeze_screening_match`. It carries the register entry's public reference (`id_registre`), a frozen snapshot of its name, nature, sanctions programme and date of birth, the similarity score, the threshold and algorithm applied, and the register version screened against. It is the evidence a compliance officer's decision rests on: the compliance journal records only aggregates (match count, top score), which prove a control took place but do not allow a ruling. Snapshots rather than joins, so the evidence survives the register entry being delisted. Retained five years (art. L.561-12 CMF).
`functional` `compliance` `security`

### Screened Normalized Name (Valeur criblée normalisée)
The string actually compared during a freeze screening, after `NameNormalizer` strips accents, uppercases and collapses punctuation — the association "TECHNO +" is compared as "TECHNO". It is frozen at screening time on each Screening Correspondence, because it is the value that produced the score and must survive a later correction of the dossier name. Showing only the raw name leaves a high score against a dissimilar-looking register entry unexplained.
`functional` `compliance`

### Self-completion Attestation
The association's declaration "Je confirme avoir rempli moi-même mon dossier Mollie", offered on the last screen ("Actif") of the Bank account onboarding flow (`POST /api/mollie/connect/self-completion-attestation`). Journaled as `MOLLIE_SELF_COMPLETION_ATTESTED` in the compliance audit log with the acting user, the timestamp and the wording version (`textVersion`) only — no IP address, no user-agent, because the hash-chained journal can never be erased. Idempotent (one event per association; a second call returns the first), cannot be withdrawn, and **unlocks nothing**: the collection lock stays `canCollectDonations()`. It records a declaration; it does not prove who filled the Mollie dossier.
`functional` `compliance` `association`

### SHA-256
A cryptographic hash function used to store sensitive tokens (Magic Links, Refresh Tokens) in the database. Only the hash is persisted — the original token cannot be reconstructed from the hash.
`security` `technical`

### Signatory attestation (Attestation du signataire)
The sentence the association user must tick each time it saves the authorised receipt signer (name, role) and the **Receipt signature**: « J'atteste être le signataire désigné ci-dessus ou disposer de son autorisation expresse pour apposer sa signature sur les reçus fiscaux émis au nom de l'association. » Refused with a 422 when not ticked. Every save appends a `RECEIPT_SIGNATURE_ATTESTED` event to the hash-chained compliance audit log, in the same transaction: signer name and role, mode, SHA-256 of the image, the exact attested sentence, the acting user and the timestamp. Because the attestation guards the identity printed on receipts, the signer name and role are no longer editable through the profile `PATCH /api/association/me` — only through `PUT /api/association/me/signatory` (`SignatoryService`). It records a declaration; it does not prove the signer's identity.
`functional` `compliance` `association`

### SIREN
A 9-digit identification number assigned to each French company or association (Business Directory Identification System). Used on CommonLink to identify associations during registration (via the Business Directory) and to identify beneficiaries when added by an association (via the INSEE Sirene API). An association signed up with its RNA can add its SIREN on its profile (« SIREN, si votre association en a un », billing sprint F2): exactly 9 digits, never erased by an empty field, addable after verification while none is set and frozen once set on a verified association, refused when another association already carries it, and refused when the Recherche d'entreprises registry ties it to another RNA (best effort: no answer accepts it). An association identified by its SIREN can only record that SIREN (any other → 409; the field is prefilled and locked, billing sprint F2 bis). It becomes the Qonto client's `tax_identification_number` and E-invoicing address; without it, billing falls back on the SIREN of the curator registry pre-check (see Qonto client).
`business` `technical`

### SIREN-only Signup (Inscription sans RNA)
The sign-up path for an association that holds a SIREN but no RNA, and is therefore absent from the RNA (JOAFE) search the standard flow relies on. The user types a SIREN, the browser queries the Recherche d'entreprises open registry directly — keyless and CORS-open, exactly as the standard flow queries the JOAFE dataset for RNA numbers — and the returned name and registered-office address are displayed for confirmation — read-only, as in the RNA flow. The SIREN is written to `siren` and, unless the server finds a Resolved RNA for it at profile creation (2026-11-26), to `identifier` too (the mandatory primary identifier), since Mollie's `registrationNumber`, the Cerfa receipt and the mandate PDF read `siren` directly. No schema change: `identifier` stays mandatory, and its "RNA or SIREN" semantics predate this path. Eligibility is unaffected — a non-association or inactive SIREN is flagged to the user but never blocked at sign-up, the ruling staying with the curator registry pre-check at KYC.
`functional` `business`

### SIRET
14-digit identification number for a French establishment, composed of the SIREN (9 digits) followed by the NIC — Internal Classification Number (5 digits). Identifies a specific establishment of an organization (headquarters, branch, subsidiary). On CommonLink, the SIRET can be used instead of the SIREN to select a beneficiary with more precision.
`business` `technical`

### Smart Contract
An autonomous program deployed on a blockchain that executes predefined rules automatically. On CommonLink, smart contracts handle donation certification and NFT badge minting without human intervention. Each campaign is linked to a smart contract address (e.g., `0x4f8a…3c2e`).
`blockchain` `technical`

### Soulbound Token
A type of NFT that cannot be transferred or sold. All CommonLink badges are soulbound — they are permanent attestations attached to the recipient's account. This prevents badge trading and ensures authenticity.
`blockchain`

### Stateless Session
The authentication model used by CommonLink. The server does not store session data — authentication state is carried entirely by JWT tokens sent with each request. This makes the system scalable and eliminates session hijacking risks.
`technical` `security`

### Swagger UI
The interactive API documentation interface accessible at `/api/docs`. Allows developers (and curious team members) to browse all endpoints, see request/response schemas, and test API calls directly from a browser.
`technical`

---

## T

### Testcontainers
A testing library that spins up real database instances (PostgreSQL) in Docker containers for integration tests. Ensures tests run against a real database rather than mocks.
`technical`

### Token Hash Service
An internal utility that generates cryptographically random tokens and computes their SHA-256 hashes. Used for both Magic Links and Refresh Tokens to ensure that only hashes — never raw tokens — are stored in the database.
`technical` `security`

### Transaction
A recorded donation event. Each transaction has: a unique ID, a blockchain hash (for on-chain verification), the donor reference, campaign reference, amount, status (`confirmed`, `pending`, or `failed`), and date. Transactions are displayed in the campaign detail view.
`functional` `blockchain`

### Transfer receipt confirmation (cash-out receipt confirmation, Confirmation « Virement reçu »)
The association states that a HelloAsso payout (`idCashOut`) reached its bank account, making its donations of that
payout `AVAILABLE` before the **Settlement delay** ends (CEO decision Q3: the association alone). Never trusted on
the click: each donation is re-read at HelloAsso and must be `CashedOut` in that payout, else
`409 CASH_OUT_NOT_CASHED_OUT`; withdrawn donations are left out; no active HelloAsso link → `409 HELLOASSO_NOT_LINKED`.
One transaction, idempotent, journal `CASHOUT_RECEIPT_CONFIRMED`. `POST /api/association/cash-outs/{idCashOut}/receipt`
(`CashOutReceiptService`).
`functional` `association` `compliance`

### Transparency Badge
A badge category specifically tied to financial accountability. Examples: "Budget Équilibré" (published a balanced budget), "Transparence Totale" (all outgoing payments documented), "Rapport Certifié" (end-of-campaign report anchored on IPFS).
`functional` `blockchain`

### Two-Step Delete
A UX safety pattern used throughout the campaign editor (budget lines, milestones, beneficiaries) where a first click replaces the delete button with a confirmation prompt ("Confirmer ?"), and only a second click within a short window triggers the actual deletion. Prevents accidental data loss. After the timeout the button reverts to its default state without deleting.
`functional`

---

## U

### Unique Mandate Reference (RUM)
The reference of a SEPA direct debit mandate (Référence Unique de Mandat), assigned by Qonto when the mandate is created and returned by its API (`unique_mandate_reference`, unique, 35 characters at most). With the creditor's [[SEPA Creditor Identifier (ICS)]] it identifies the mandate; every debit carries it. A new mandate (account change, lapse, signature after a revocation) gets a new RUM. Shown in the "Mandat de prélèvement" tab and printed on the [[Direct debit mandate document]].
`functional` `compliance`

### USDC
A stablecoin (digital currency pegged 1:1 to the US Dollar) used on the Polygon network for crypto wallet donations. Donors who choose the wallet payment method transact in USDC on Polygon.
`blockchain`

### UserDto
The data object representing a user in API responses. Contains: id, email, role, display name, avatar URL, auth provider, email verification status, and creation date. Entities are never exposed directly — they are always mapped to DTOs.
`technical`

---

## V

### VOP (Verification of Payee)
Service de vérification de l'identité du titulaire d'un compte bancaire via son IBAN. Permet de confirmer que le nom enregistré sur le compte correspond bien à l'organisation bénéficiaire déclarée. Sur CommonLink, le service VOP est intégré via l'API Mollie Verify Payee (`POST /v2/business-accounts/payee-verifications`, fonctionnalité bêta de Mollie Business Accounts). Résultats possibles : **MATCH** (correspondance exacte), **CLOSE_MATCH** (correspondance approximative avec nom suggéré), **NO_MATCH** (pas de correspondance), **NOT_POSSIBLE** (la banque ne supporte pas VOP pour cet IBAN, ou le service Mollie est indisponible). Un mode démo simule les résultats selon le dernier chiffre de l'IBAN — actif par défaut en local et staging ; désactivé en production, où un jeton Mollie réel (`VOP_API_TOKEN`) est requis. Un IBAN VERIFIED ayant déjà reçu un paiement ne peut plus être supprimé : il peut seulement être désactivé (`active=false`), ce qui l'exclut de la sélection de paiement sans perdre l'historique.
`technical` `functional` `security`

### Verified Association
An association that has completed the KYC process: SIREN validated via the Annuaire des Entreprises, RNA confirmed, and identity reviewed. Verified associations display a green checkmark badge on their card and receive the "Organisation Vérifiée" NFT.
`functional` `business`

---

## W

### Widget Token
A cryptographically random public identifier (`clk_` prefix + 24 bytes Base64url = 32 chars, 192 bits of entropy) that authorises a donation widget embed. Scoped to one association; the backend resolves the token to the association and its destination campaign on every request. Rotatable/revocable at any time from the association dashboard — rotation is immediate and invalidates any existing embed snippets using the old token. Stored as `widgetToken VARCHAR UNIQUE` on `association_profiles`; generated via `POST /api/association/me/widget/token`.
`technical` `security`

### Wallet (Crypto Wallet)
A payment method for donors who prefer to donate via cryptocurrency. Transactions use the Polygon network with USDC. When selected, the donation modal displays the estimated gas fee. This is the only payment method that involves direct blockchain interaction by the user.
`functional` `blockchain`

---

## A

### Async Receipt
The asynchronous generation of a Cerfa 2041-RD tax receipt PDF after a donation is confirmed. Triggered by a `DonationConfirmedEvent` published synchronously at the end of `DonationService.confirmDonation`. The event listener (`DonationReceiptService.onDonationConfirmed`) is annotated `@TransactionalEventListener(AFTER_COMMIT)` + `@Async`: it fires only after the confirmation transaction commits, on a separate thread. Steps: generate PDF → compute `keccak256` hash → enqueue `RECORD_DONATION` on-chain job via `OnchainOutboxService` with `correlationKey="DONATION:<id>"`. A `@Scheduled` reconciler re-enqueues confirmed donations whose job is missing (crash-safe). The webhook response path is never blocked by PDF generation.
`technical` `blockchain`

---

## D

### Donation Widget
An embeddable iframe-based donation form that any association can drop onto their own website with a single line of HTML (`<script src="…/widget.js" data-widget-token="clk_…">`). The script (`app/public/widget.js`) injects a sandboxed `<iframe>` pointing to a CommonLink-hosted page (`/{locale}/embed/donate/{widgetToken}`). The donor fills in identity and payment details, is redirected to Mollie's hosted checkout, and lands on a CommonLink confirmation page. The association controls which campaign receives the donations via the [[Widget Token]] and [[Destination Campaign]]. No server-side code is required on the association's website.
`functional` `technical`

### Destination Campaign
The campaign configured by an association as the recipient of all donations received through their widget. Set in the association dashboard under **Profile → Widget** tab. Must be in `LIVE` status for the widget to accept donations — if the configured campaign is not live, the widget refuses to create donations until it goes live. Stored as `widgetDestinationCampaign` on `AssociationProfile`; set via `PATCH /api/association/me`. Changing the destination immediately redirects future donations; past donations are unaffected.
`functional` `technical`

### DashboardStats
Aggregate payload returned by `GET /api/association/dashboard`. Contains: `totalRaisedActive` (sum of confirmed donations on LIVE campaigns), `activeCampaignCount`, `nextMilestone` (closest unfinished milestone), `avgProgress` (mean raised/goal ratio across LIVE campaigns), `donations6Months` (six monthly buckets), and `recentActivity` (last 10 events).
`technical` `backend` `association`

### ActivityType
Enum classifying events in the dashboard activity feed: `DONATION`, `MILESTONE_REACHED`, `PAYMENT`. Initially only `DONATION` events are populated; others are added in Steps 4/6.
`technical` `backend`

### MonthlyPoint
A single data point in the 6-month fundraising chart: `month` (ISO string "YYYY-MM") and `amount` (euros raised that calendar month). Months with no donations are included with `amount = 0`.
`technical` `frontend` `backend`

### nextMilestone
Dashboard field identifying the campaign milestone closest to being reached — i.e. the unfinished milestone (status ≠ REACHED) across all LIVE campaigns with the smallest positive `targetAmount − campaign.raised`. Null when no such milestone exists.
`technical` `backend` `association`

### Donation Public Ref
An opaque UUID minted server-side (`PublicWidgetService.createDonation`) before the Mollie payment is created, since Mollie's own payment id does not exist yet at redirect-URL construction time. Carried alone as the `ref` query param on the Mollie success redirect URL — no donation value rides on a URL — and never on the cancel URL. Stored on `Donation.publicRef` (`donations.public_ref`, partial unique index). Looked up by the public, unauthenticated `GET /api/public/widget/donations/{ref}/status` endpoint: `/return` polls it to wait for confirmation, and the CommonLink iframe on the association's page reads the confirmed `purchase` values from it. Before confirmation it returns only PENDING; once CONFIRMED, the payment method, amount, currency, campaign id and name, association name and anonymity choice — never the donor's identity. Whoever holds the ref can read those values, so the ref is removed from the association's address bar as soon as the loader reads it ([[Donation Success Flag]]).
`technical` `backend`

### Donation Success Flag
Query parameters `cl_donation=success&cl_ref=<donation ref>` that `/return` appends to the association's campaign page URL on the redirect back (`withDonationSuccessFlag` in `EmbedDonateReturnClient.tsx`), only after the server reported the payment `CONFIRMED` — never on a cancelled payment or an expired confirmation poll. The CommonLink loader on that page (`widget.js`, `landing.js`, iframe bridge) removes both from the address bar at once, passes the ref to its iframe as `clRef` (loaded eagerly), and remembers a relayed ref in `sessionStorage` so a reload never repeats the `purchase` event. The flag itself is only a trigger: the event values are read from the server, so editing the URL cannot change them. When the donation started on the landing page opened directly (`/lp` top-level, e.g. an ad's destination), the return target is that `/lp` page itself — `/return` accepts this widget's own landing page without the allowlist — and `/lp` reads the flag server-side, cleans the URL and pushes `purchase` into its own dataLayer (its GTM and cookie banner), where `begin_checkout` fired.
`technical`

### Campaign Page URL (`widgetAllowedOrigin`)
The full URL of the page where the association publishes its campaign, on its own site and with the technique of its choice (static HTML export, `landing.js` script or iframe). Stored whole in `AssociationProfile.widgetAllowedOrigin` (scheme, host, port, path and query; fragment dropped; up to 2048 characters since V85 — values saved earlier may be a bare origin, still valid). It is the post-payment return target of the landing page embeds, and its origin is the only one `/return` redirects to. The field keeps its historical name.
`technical` `functional`

### Diffusion Tab
The association settings tab (`components/settings/diffusion/DiffusionTab.tsx`, tab id `diffusion`) that merged the former Widget and Landing page tabs on 2026-10-14, then was reorganised on 2026-10-15 into three numbered cards: 1 · destination campaign and diffusion link (`CampaignSetupCard`, LIVE campaigns only), 2 · landing page theme, logo and preview (`LandingAppearanceCard`), 3 · [[Diffusion Method]] (`DiffusionMethodCard`): the association picks ONE method in a radio group (`MethodPicker`) and only its settings are shown (`MethodSettings`): status badges, the direct link or the campaign page URL (`CampaignPageUrlField`, see [[Campaign Page URL (`widgetAllowedOrigin`)]]), the code(s) to paste or the standalone HTML export (`HtmlExport`, generated only while that method is selected and once GTM is set), the GTM container (`GtmField`, with the cookie-consent warning and head/body tags when the host page loads GTM) and the event parameters for a developer. The bare `/embed/donate` iframe URL is not offered: it had no bridge, so no event reached the association's GTM. Unlocked with the same gate as before (`bankDone`). Translation keys live under `settings.diffusion.*` (`campaign`, `token`, `pageUrl`, `tracking`, `appearance`, `preview`, `methods`); the former `settings.widget.*` and `settings.landing.*` namespaces no longer exist.
`functional` `technical`

### Diffusion Method
How an association publishes its donation page, picked in the [[Diffusion Tab]] and stored on its profile (`association_profiles.embed_type`, Kotlin enum `EmbedType`, migration V86; NULL until first picked, the tab then defaults to `script`, or `direct` while no campaign page URL is set). The values are the `embed_type` wire values sent to GTM (`direct`, `script`, `iframe`, `html`, `widget`, see `EmbedType` in `app/src/lib/gtm.ts`), serialised in lowercase over the API. Settings state only: no public endpoint reads it, and switching method does not remove a code already pasted on the association's site. FR: « méthode de diffusion ».
`functional` `technical`

### dataLayer Bridge (iframe to host)
The postMessage channel (`cl-widget-gtm-event`, constant `GTM_EVENT_MESSAGE_TYPE` in `app/src/lib/gtm.ts`) that delivers the GA4 ecommerce events (`begin_checkout`, `purchase`) from the CommonLink iframe to the association's own page `window.dataLayer`, since a cross-origin iframe's `dataLayer` is invisible to the host's GTM. Receivers: `public/widget.js` (widget embed and the `gtm-export` page), `public/landing.js` (script embed) and `gtmIframeBridgeScript` (raw `<iframe>` embed — pasted by the host right after the iframe tag, it also adds `?parentOrigin=` to the iframe `src`). Every receiver accepts only its own iframe and the CommonLink origin. When embedded through one of these receivers (`parentOrigin` set), `/embed/donate` and `/lp` do not load GTM themselves, so each event is processed once, by the association's container and under its consent; a host page without the GTM tags tracks nothing. With `?clDebug=1` on the host page, the receivers log every host `dataLayer.push` and the full state (debug aid, removable).
`technical`

## G

### GA4 Ecommerce Donation Tracking
Google Analytics 4 ecommerce events delivered to the association's own page `window.dataLayer` (via `app/src/lib/gtm.ts`) to track the donation funnel for Ad Grants reporting, under the association's GTM and consent. `begin_checkout` fires client-side right before the donor is redirected to Mollie's hosted checkout (`useGuestDonation`), using the [[Donation Public Ref]] as `transaction_id`, and is relayed to the host page through the [[dataLayer Bridge (iframe to host)]]. `purchase` fires on the association's page after the donor comes back: `/return` waits (up to 30s) for the server to confirm the payment, redirects with the [[Donation Success Flag]], the host loader hands the ref to its iframe, and `PurchaseRelay` reads the confirmed values from `GET .../donations/{ref}/status` and relays the event — relay only, never pushed in the iframe. Never fired for a cancelled or unconfirmed payment, never built from URL values, never sent from `/return` (which loads no GTM, RGPD). Both events carry `items: [{item_id: campaignId, item_name: campaignName}]` and `affiliation: associationName`; `purchase` additionally carries the payment method. `begin_checkout` additionally carries how the amount was chosen: `amount_source` (`preset` button or `custom` typed amount, for the submitted amount), `first_amount` and `amount_changes` (distinct consecutive choices; a typed amount counts once, on blur or on submit) — see `lib/donation/amountChoice.ts`. Both events also carry `embed_type` (`direct`, `script`, `iframe`, `html` or `widget`): each embed code passes it to the page as `clEmbed` (`landing.js`, the iframe bridge, `widget.js` — `html` when its tag carries `data-embed="html"`, set by the standalone export), and the page falls back on what its route implies for codes copied before it existed — see `EmbedType` / `resolveEmbedType` in `lib/gtm.ts`. These params, like `anonymous`, sit outside `ecommerce`: they reach a tag only once the association maps them to data layer variables in GTM, which the Diffusion tab's GTM card tells it.
`technical` `functional`

## P (continued)

### Available balance (disbursable balance, Solde disponible)
What an association can still commit on a campaign: available donations − `CONFIRMED` payouts −
`PENDING` payouts (`PayoutService.computeAvailableBalance`). Available donations are those whose
funds reached the association's bank account (`funds_available_at` set,
`DonationRepository.sumAvailableAmountByCampaignId`): Mollie donations at confirmation, HelloAsso
donations only once paid out and the **Settlement delay** elapsed, never once withdrawn (refunded or contested, see
**Cash-out tracking**). The same donation base backs the confirm-time check
(`PayoutConfirmer`). A payout refused for this balance alone, at creation or confirmation, gets
a `409` with `code: FUNDS_NOT_AVAILABLE`, `disbursable` (the amount still usable, never negative), `inTransit`
and `atProvider` (HelloAsso donations paid out but not arrived, and still held by HelloAsso — zero for Mollie)
— see `FundsNotAvailableException`; the Payments tab reads the same figure as **Campaign funds** `disbursable`; with any other blocking reason the `409` stays uncoded. `PENDING` payouts are reserved so that
several pending payouts cannot together exceed the funds raised. Deliberately different from the
donor-side **FIFO Donation Allocation**, which counts only `CONFIRMED` payouts: the two figures
diverge by the amount of pending payouts. A `PENDING` payout nothing will resolve stops being
reserved only once the association cancels it (`CANCELLED`).
`functional` `association`

### Payout
An outgoing payment from a campaign to a payee (beneficiary). Created as `PENDING` when the association initiates it. Confirmation initiates a real SEPA transfer through **Bridge API**, and the payout stays `PENDING` until the association has authorised that transfer with its own bank and the bank has settled it; only then does it become `CONFIRMED` and a `RECORD_PAYOUT` on-chain job get enqueued. A bank rejection is the one terminal failure: `FAILED`. A link that expires or is revoked without ever being authorised is not a failure — nobody asked the bank for anything, so the payout returns to a retryable `PENDING`, its authorisation URL is cleared and its amount goes back to the campaign's confirmable balance. A `PENDING` payout with no transfer in progress (null Bridge status) can be withdrawn by the association: `CANCELLED`, after any known payment link has been revoked.
`domain` `backend` `association`

### Bridge API
Open Banking provider used to initiate the outgoing SEPA transfer of a confirmed payout (`POST /v3/payment/payment-links`). The **association is the debtor**: it authorises the transfer with its own bank, and the funds move directly from its account to the payee IBAN. Bridge never holds the funds and CommonLink holds no payment account, which is why no account provisioning or beneficiary registration is required. Authenticated with `Client-Id` / `Client-Secret` / `Bridge-Version` headers — server-side only, never exposed to the frontend. Sandbox and production share the same host and differ only by credentials, so the environment is selected by `app.bridge.demo-mode` rather than by URL. Distinct from **Mollie**, which handles incoming donations: Bridge is used only for disbursement.
`technical` `backend` `external`

### Dynamic beneficiary
Bridge feature by which the destination IBAN travels inside the payment-initiation request (`transactions[].beneficiary.iban`) instead of referencing a pre-registered beneficiary. This is what makes the CommonLink flow a direct IBAN → IBAN transfer: a payee IBAN that is VERIFIED is on its own a valid destination, with nothing to register anywhere. Requires activation by Bridge on the account — a request carrying a dynamic beneficiary on a non-activated account is answered `403 payment_link.dynamic_beneficiary_not_allowed`, never silently redirected.
`technical` `backend` `external`

### Masked read-back
Bridge's read endpoints return a stored IBAN partially hidden (`FR76XXXXXXXXXXXXXXXXXXXX250`), disclosing only the country code, the check digits and the trailing characters. The destination check run before an authorisation URL is handed to an association therefore compares what Bridge *discloses*, never the whole IBAN: a disclosed character contradicting the IBAN sent refuses the transfer, and a read-back disclosing too little is refused rather than passed off as verified. See `docs/legal/verification-payee-iban.md`, points 4.5 and 6.
`technical` `backend` `external`

### BridgePaymentStatus
State of the Bridge initiation for a payout. The first six values are Bridge's ISO 20022 transaction statuses: `CREA` (link created, not yet authorised at the bank), `ACTC` (accepted, awaiting bank authorisation), `PDNG` (authorised, settling), `ACSC` (settled — terminal success), `RJCT` (rejected by the bank — terminal failure), `PART` (partial, only meaningful for bulk transfers). The last two describe the payment link rather than a transfer: `LINK_EXPIRED`, `LINK_REVOKED`. They are neither failures nor states a payout is ever stored in — reaching one releases the payout back to a retryable `PENDING` with a null Bridge status. A `CREA` or `ACTC` request loses to a dead link, since the URL that would let the association authorise it no longer works; from `PDNG` on the bank is executing and the link's fate no longer matters. Kept deliberately separate from **PayoutStatus** so the accounting lifecycle that balance, KPI and breakdown computations rely on keeps its meaning. Only `ACSC` promotes a payout to `CONFIRMED`.
`technical` `backend`

### Bank authorisation URL
The `url` returned by Bridge when a payment link is created (`bridgeCheckoutUrl` on a payout), where the association authenticates with its bank to authorise the transfer. Stored rather than merely returned, so an interrupted authorisation can be resumed from the Payments tab for as long as the link lives. CommonLink sets that lifetime itself, sending `expired_date` on creation from `app.bridge.link-validity` (one day by default, configurable per environment); Bridge's own fallback of 15 minutes applies only when the field is omitted, which it never is. Once the link dies the URL is cleared and the payout is un-stranded by returning to `PENDING` for a fresh confirmation, not by resuming a dead link.
`technical` `association`

### PayoutKind
High-level category of a payout used for budget variance reporting: `REMUNERATION` (personnel, category 64) or `EXPENSE` (all other operational charges, categories 60–65). Derived from the French plan comptable `typeCode`.
`technical` `backend`

### PayoutStatus
CommonLink's accounting lifecycle for a payout: `PENDING` (created, awaiting confirmation) → `CONFIRMED` (the bank settled the transfer, on-chain job enqueued) or `FAILED` (terminal error; on the Bridge path, a transfer the association's bank refused). `PENDING` is also returned to: an initiation that never reached Bridge, or a link that died unauthorised, releases the payout so it can be confirmed again. `CANCELLED` (terminal): withdrawn by the association while `PENDING` with a null Bridge status — never sent, or released after a failed initiation or a dead link; refused while a transfer may be under authorisation at the bank. `FAILED` and `CANCELLED` reserve nothing on the available balance. A settlement Bridge still reports on a `CANCELLED` payout is recorded (`CONFIRMED`) and raises `PAYOUT_SETTLED_AFTER_RELEASE`. `CONFIRMED` means the bank settled, **not** merely that an order was accepted — see **BridgePaymentStatus** for the bank-side state.
`technical` `backend`

### typeCode (payout)
French plan comptable accounting code stored on a payout, e.g. `"60-mat"` (matières/fournitures), `"64-rem"` (rémunérations), `"65-ges"` (frais de gestion). Used in the Payments tab expense type dropdown and to map actual spending to budget lines in reporting (Step 8).
`technical` `backend` `association`

### RECORD_PAYOUT
14th `OnchainJobAction` variant, enqueued when a payout is confirmed. Carries `RecordPayoutPayload(payoutId, campaignId, amountCents)`. The Solidity function `recordPayout(bytes32, bytes32, uint256)` must be deployed to `CommonLinkRegistry` before the worker can dispatch it (currently stubs with `NotImplementedError`).
`technical` `onchain`

### Donor read scope
The single place (`DonorReadScope`) through which every donor-side read resolves who is asking and what they may see. It answers three questions: which `DonorProfile` belongs to the authenticated user, whether that donor has actually made a confirmed donation to a given campaign, and whether a given donation is theirs. It exists as one component rather than one check per endpoint because the rest of the backend is built on the mirror path (association → ownership), and a rule restated per endpoint drifts. A resource that does not exist yields 404; one that exists but belongs to someone else yields 403 — never the reverse, so a probe learns nothing.
`technical` `security` `backend`

### Estimated tax reduction
Figure shown on the donor dashboard: the sum, **over receipted donations only**, of `amount × the rate of the fiscal mandate in force on the date of that donation` (66 % or 75 % — see **MandateEligibility**). Three properties matter. It is a sum of lines, not a global percentage: a donor funding both a 66 % and a 75 % association mixes rates. The rate is historical, not current: a donation made under a mandate revoked since still opened a right at the time, and the donor has already declared it. And a donation without a `DonationReceipt` contributes nothing, because the Cerfa receipt is the instrument of the reduction and none is issued without an active mandate. The 20 %-of-taxable-income ceiling is not applied, so the wording must always say "estimated" and never present the amount as acquired.
`functional` `business` `donor`

### Récit d'impact (Campaign Story)
A free-text narrative an association writes for one campaign, describing what the donations achieved. Stored one-to-one with the campaign (`CampaignStory`, `campaign_stories`), no version history — a second save overwrites the text in place. `publishedAt` gates visibility: null is a draft visible only to the authoring association in its campaign editor ("Récit" tab); once set by an explicit "Publier" action it becomes visible to donors who funded that campaign, on the campaign's bilan page. Publishing is one-directional this sprint — there is no unpublish action, and the editor's autosave of the text field always sends `publish: false` so it can never silently take a draft live. Distinct from [[Impact]] (`Campaign.impactGoals`), the shorter qualitative field an association fills in when creating the campaign — the story is optional, longer-form, and written any time after.
`functional` `business`

### Galerie d'impact (Impact Gallery)
The donor-facing "Impact de mes dons" page (`/dashboard/donor/impact`): one card per campaign the donor has funded with at least one confirmed donation, filterable by cause. Each card's wording is built entirely from the campaign's [[Récit d'impact]] (once published) or its `impactGoals`, in the fixed collective phrasing "Ce projet a [texte]. Vous y avez contribué." — never a donor-specific amount or percentage, even for a single-donor campaign where the share would be trivial to compute (decision D6, option A: project-level figures only). The same wording and card feed a share modal (LinkedIn/X/WhatsApp links, downloadable SVG card) reachable from both the gallery and a campaign's bilan page.
`functional` `business` `donor`

### Récapitulatif fiscal annuel (Annual Fiscal Recap)
One row per calendar year (Europe/Paris) with at least one receipted donation, shown in the "Reçus fiscaux" tab of Mes dons: donation count, total amount, and [[Estimated tax reduction]] restricted to that year — same rate-resolution algorithm as the dashboard-wide estimate, just grouped by year instead of summed globally. Each year has a downloadable PDF recap listing every receipted donation of that year with the association name, date, amount, Cerfa receipt number and applied rate. The per-line PDF total is computed the same unrounded-then-rounded-once way as the tab figure specifically so the two never disagree by a rounding cent on the same donations.
`functional` `business` `donor`

## Z

### Zustand
The state management library used in the frontend. Stores are organized by domain (auth, toast, etc.). The auth store holds access tokens, refresh tokens, and user data in memory — never in localStorage (to prevent XSS attacks).
`technical`
