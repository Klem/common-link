# Facturation de la commission de CommonLink aux associations

**Fiche de contrôle — hors dispositif LCB-FT (voir avertissement au point 1)**

| | |
|---|---|
| **Entité** | CommonLink |
| **Nature du document** | Fiche descriptive d'un dispositif mis en place, destinée à la commission juridique |
| **Rattachement** | Aucun — la facturation porte sur la rémunération de CommonLink par l'association ; elle ne relève d'aucune des six responsabilités du dispositif LCB-FT |
| **Date de rédaction** | 16 décembre 2026 |
| **État** | **En production** (sprint facturation partie 1) : le calcul mensuel des factures (point 3), leur émission chez Qonto et leur envoi (point 4), le rappel 5 jours avant le prélèvement (point 5), le prélèvement et le suivi de son résultat (point 6) ; en production, tout prélèvement en échec et toute facture non prélevée se traitent **à la main** à partir d'une alerte (point 7.1). **Non encore déployés** (branche de la facturation partie 2, non fusionnée, code livré du 14 au 16 décembre 2026) : la nouvelle présentation, le report au 15 et le règlement par virement après un échec (points 7.2 à 7.5), le suivi des virements (point 8), la contestation par un curateur, à l'écran de la fiche de l'association (point 9), l'écran Facturation de l'association (point 10), la suspension pour impayé décidée par un curateur et sa levée (point 9 bis) ; puis, livrés le 17 décembre 2026 sur la même branche (réponses de Julian du même jour) : le contrôle des 15 jours de préavis avant une suspension, les e-mails de suspension et de levée, la levée automatique seulement quand plus rien n'est dû, y compris après un nouveau mandat de prélèvement (point 9 bis), et l'historique conservé des contestations (point 9). **Non livré** : l'historique du règlement de chaque facture (point 13) |
| **Rédacteur** | Équipe technique CommonLink |

---

## 1. Avertissement sur la portée de ce document

CommonLink perçoit de chaque association une rémunération de 8 % HT des dons encaissés, soumise à une TVA de 20 %
(la « commission » des conditions générales). Ce document décrit comment la plateforme la calcule, la facture et la
fait régler. Le mandat de prélèvement SEPA par lequel l'association autorise ce règlement est décrit à part, dans
`mandat-prelevement-sepa.md` ; la présente fiche y renvoie pour la signature, la caducité, la révocation et le
changement de compte.

Ce document ne porte sur aucun contrôle LCB-FT et aucune conclusion sur le dispositif LCB-FT ne peut en être tirée.
Il décrit ce que la plateforme fait **à la date de rédaction**, vérifié dans le code. Chaque point distingue ce qui
est en production de ce qui est livré dans le code mais **non encore déployé**. Ce qui a été décidé mais n'est pas
réalisé est signalé comme tel (point 13).

Les classes citées appartiennent au serveur de la plateforme (`api/src/main/kotlin/org/commonlink/`).

## 2. Les acteurs

| Acteur | Rôle |
|---|---|
| L'association | Reçoit une facture par mois où elle a des dons encaissés à facturer, la règle par prélèvement sur son mandat de prélèvement SEPA, ou par virement quand un prélèvement n'est pas possible. Elle ne paie aucun frais de prélèvement. Les e-mails partent à son adresse de contact. |
| CommonLink | Émetteur des factures et créancier des prélèvements (identifiant créancier SEPA `FR77ZZZ8B4614`). Ses e-mails sont envoyés par la plateforme, jamais par Qonto. |
| Qonto | Banque de CommonLink. Numérote et conserve les factures (outil de facturation de Qonto), produit leur PDF, présente les prélèvements à la banque de l'association et reçoit les virements. La plateforme ne demande jamais à Qonto d'envoyer une facture par e-mail et crée chaque prélèvement sans notification au client (`notify_client` à faux, `QontoBillingTypes.kt`) ; qu'aucun e-mail de Qonto ne parvienne à l'association n'a pas été observé (point 13). |
| L'équipe finances | Reçoit en copie, à l'adresse configurée (`APP_FINANCE_NOTIFICATION_EMAIL`, prévue pour finances@common-link.org), les alertes qui demandent un geste humain (point 11). Marque une facture payée dans Qonto quand un virement n'y est pas rattaché automatiquement. |
| Le curateur | Relie l'organisation Qonto de CommonLink à la plateforme (« Connecter Qonto », fiche du mandat, point 2). Non encore déployé : peut contester une facture et lever la contestation, suspendre la collecte pour impayé et lever la suspension, depuis la carte « Factures CommonLink » de la fiche de l'association (points 9 et 9 bis). |

## 3. Le calcul mensuel (en production)

Classes : `MonthlyInvoiceScheduler`, `MonthlyInvoiceService`, `MonthlyInvoiceWriter`, `BillingCalculator`,
`BillingPeriod`.

**Quand.** Le 1er de chaque mois, à partir d'1 h du matin (heure de Paris, délai réglable
`BILLING_INVOICE_SWEEP_GRACE`), la plateforme calcule les factures du mois précédent. Le délai d'une heure laisse un
paiement de 23 h 59 être relu chez HelloAsso et compté dans son mois. La tâche passe toutes les heures en production
(15 minutes ailleurs) ; arrêtée le 1er, elle rattrape le calcul à son redémarrage. Un mois terminé n'est jamais
recalculé.

**Base.** Les dons encaissés de l'association : un don compte dès que son paiement est confirmé (date d'encaissement
enregistrée pour le don, mois de Paris), quel que soit le prestataire de paiement. Un don n'est facturé qu'une fois :
chaque don facturé est rattaché à sa facture (`billing_invoice_donations`), et la base de données refuse qu'il le
soit deux fois. Une seule facture par association et par mois, garantie par la base de données, y compris si la
plateforme tourne en plusieurs exemplaires. **Aucune facture sans don encaissé à facturer.**

**Lignes.** Une ligne pour les dons encaissés du mois facturé ; une **ligne de retard** pour les dons encore non
facturés du mois qui précède (encaissés après l'établissement de sa facture, ou mois resté sans facture), libellée
« Dons encaissés en {mois} non facturés jusqu'ici (base : …) » (`MonthlyInvoiceTexts`). Une facture peut ne porter
qu'une ligne de retard. Un don non facturé plus ancien (pour la facture de janvier : antérieur au 1er décembre) n'est
jamais facturé automatiquement : il déclenche une alerte et une personne décide.

**Montants.** Sur chaque ligne : 8 % HT de la base de la ligne, arrondis au centime une seule fois sur la ligne
(jamais don par don), puis TVA de 20 % de ce montant, arrondie au centime ; total de la ligne = HT + TVA. Les totaux
de la facture sont la somme de ses lignes, TVA comprise, comme les calcule Qonto pour une facture à plusieurs lignes
(`BillingCalculator`). Les taux sont figés sur chaque ligne. Tous les montants sont des décimaux exacts au centime.

**Échec.** Une association dont la facture ne peut pas être calculée déclenche une alerte et est reprise au passage
suivant, sans bloquer les autres.

## 4. La facture : émission chez Qonto et envoi (en production)

Classes : `MonthlyInvoiceIssueService`, `MonthlyInvoiceIssueStore`, `MonthlyInvoiceDeliverer`, `MonthlyInvoiceTexts`,
`MonthlyInvoiceEmail`, `SmtpEmailService.sendMonthlyInvoice`. Interrupteurs : `BILLING_INVOICE_ISSUE_ENABLED`
(actif en production, inactif en local et en préproduction) et `BILLING_E_INVOICING_ENABLED`.

**Conditions préalables.** Avant tout appel qui crée quelque chose chez Qonto, la plateforme vérifie que les lignes
font le total de la facture, que la facture citée par une ligne de retard a déjà son numéro, que l'association a une
adresse de contact et que sa fiche client chez Qonto est complète (nom, adresse, SIREN, à défaut RNA). Sinon la
facture attend, une alerte part une fois par motif, et un nouvel essai a lieu au passage suivant.

**Création chez Qonto.** Qonto numérote la facture. Une ligne Qonto par ligne de facture, titre « Commission
CommonLink 8 % HT », nature « prestations de services ». Échéance : le 15 du même mois si l'émission a lieu au plus
tard le 5, sinon le 15 du mois suivant (au moins 10 jours entre la facture et l'échéance, `BillingPeriod.dueDateOf`).
Le règlement imprimé est un virement sur le compte Qonto de CommonLink. La plateforme compare le total TTC et la TVA
de Qonto aux siens : s'ils diffèrent, la facture est **bloquée** (ni envoyée ni prélevée) et une alerte demande de
l'annuler dans Qonto.

**Jamais deux factures pour une même facture.** L'état « en cours d'émission » est enregistré avant l'appel ; si la
réponse de Qonto se perd, la facture est recherchée chez Qonto (même client, même mois) au plus tôt 10 minutes après,
avant tout nouvel essai ; plusieurs factures trouvées : bloquée, avec alerte. Risque résiduel : une création dont la
réponse s'est perdue et que Qonto ne liste pas encore 10 minutes plus tard serait refaite (l'interface de Qonto ne
permet pas de le voir autrement).

**PDF.** Le PDF produit par Qonto est conservé par la plateforme (`billing_invoice_documents`). Les mentions de retard
qu'il imprime (pénalités, indemnité forfaitaire) viennent des réglages de facturation de l'organisation Qonto : la
plateforme ne les envoie pas (`QontoClient`).

**Envoi.** Si le client est joignable par le réseau de la facture électronique (relu chez Qonto à chaque envoi), la
facture est confiée à Qonto pour ce réseau, puis l'e-mail de CommonLink part sans PDF ; sinon, ou si Qonto refuse
(alerte), l'e-mail de CommonLink part avec le PDF. Destinataire : l'adresse de contact de l'association.

**Notification préalable.** L'e-mail de facture vaut notification préalable du prélèvement. Si l'association a un
mandat de prélèvement signé au moment de l'envoi, il donne le numéro, le mois, le montant TTC, la date du
prélèvement, le compte débité masqué, la référence du mandat de prélèvement (RUM) et l'identifiant créancier SEPA
(ICS), et annonce le rappel. Sans mandat signé, il demande un virement sur le compte de CommonLink (IBAN et BIC lus
chez Qonto, numéro de facture en référence) au plus tard à une date. Ce qui a été annoncé (prélèvement ou virement)
est enregistré sur la facture.

**Date annoncée.** C'est l'échéance de la facture quand l'e-mail part au moins 10 jours avant elle (jour de Paris).
L'e-mail peut partir après l'émission (PDF pas encore produit, Qonto injoignable, adresse manquante, envoi en échec) :
s'il part moins de 10 jours avant l'échéance, ou après elle, la date annoncée est reportée au 15 suivant qui laisse
au moins 10 jours (`BillingPeriod.announcedSettlementDateOf`), jamais une date passée. La facture Qonto garde
l'échéance imprimée ; l'e-mail le dit et précise qu'aucune pénalité ne s'applique ; une alerte signale chaque report.
La date annoncée est enregistrée ; le prélèvement a lieu à cette date.

**Attente.** Une facture émise qui attend encore son PDF ou une réponse de Qonto plus de 24 heures après son émission
déclenche une alerte, une fois ; les essais continuent à chaque passage. Un e-mail en échec est renvoyé au passage
suivant (un doublon reste possible si la plateforme s'arrête entre l'envoi et son enregistrement).

Non encore déployé (15 décembre 2026) : l'e-mail de facture porte le lien « Vous la retrouvez aussi dans votre
espace, rubrique Facturation » vers l'écran du point 10.

## 5. Le rappel 5 jours avant (en production)

Classes : `BillingDebitReminderService`, `DirectDebitReminderEmail`, `SmtpEmailService.sendDirectDebitReminder`.

Qonto n'informe pas l'association du prélèvement : CommonLink lui envoie un rappel par e-mail à partir de 5 jours
avant la date (au plus tard la veille si un passage a été manqué). **Un seul rappel par association et par date de
prélèvement**, garanti par la base de données (`billing_debit_reminders`), qui liste chaque facture prélevée ce jour
et le total, avec le compte masqué et la RUM, sans lien. Seules y figurent les factures que le mandat de prélèvement
en vigueur peut prélever. Sans adresse de contact, aucun rappel n'est envoyé et une alerte part.

Non encore déployé : chaque nouvelle présentation (point 7) reçoit aussi son rappel ; sa date étant fixée au moins
10 jours après l'e-mail qui l'annonce, le jour du rappel est toujours postérieur à cet e-mail.

## 6. Le prélèvement SEPA (en production)

Classes : `BillingDebitService`, `BillingDebitStore`, `BillingDebitFollower`, `BillingQontoContext`. Interrupteur :
`BILLING_DEBIT_ENABLED` (actif en production, inactif en local et en préproduction).

**Création.** Un prélèvement ponctuel chez Qonto par facture dont l'e-mail annonçait un prélèvement : montant TTC de
la facture, date annoncée, numéro de facture en référence. Qonto exige de le créer au plus tard 3 jours ouvrés avant
la date (jours ouvrés du système de paiement européen TARGET2) : la plateforme le crée le 4e ou le 3e jour ouvré avant
(pour le 15 janvier 2027 : les 11 et 12 janvier ; `BillingPeriod.debitCreationDayOf`, `lastDebitCreationDayOf`).

**Relectures avant création.** Le mandat de prélèvement est relu chez Qonto : signé, avec sa RUM, non caduc à la date
du prélèvement, et signé avant le jour de l'e-mail qui a annoncé le prélèvement (un mandat signé le jour même ou après
n'a pas été notifié pour cette facture). La facture est relue chez Qonto : déjà payée, elle passe « réglée » sans
prélèvement.

**Jamais deux prélèvements pour une même présentation.** La base n'admet qu'un prélèvement par facture et par date ;
la demande est enregistrée avant l'appel à Qonto. Si la réponse se perd, le prélèvement est recherché chez Qonto
(même référence, même mandat, même date) au plus tôt 10 minutes après, avant tout nouvel essai ; plusieurs trouvés :
le plus ancien est gardé, les autres annulés aussitôt, avec une alerte. Si le montant enregistré par Qonto diffère du
TTC de la facture, le prélèvement est annulé aussitôt, avec une alerte.

**Suivi.** Le résultat de chaque prélèvement est relu chez Qonto toutes les heures ; aucune notification de Qonto
n'est utilisée pour les prélèvements. Encaissé, la facture passe « réglée » et elle est marquée payée chez Qonto. Un
prélèvement encaissé reste relu une fois par jour pendant 70 jours (l'association peut en obtenir le remboursement
de sa banque pendant 8 semaines sans motif). Le dernier statut, le groupe et le code de motif donnés par Qonto sont
conservés tels quels sur le prélèvement. La date du dernier prélèvement présenté est enregistrée sur le mandat de prélèvement (caducité, fiche du
mandat, point 8.2).

## 7. Les échecs

### 7.1 En production : traitement à la main

En production, la facture passe « règlement en échec » avec une alerte, et rien n'est présenté de nouveau
automatiquement, dans tous ces cas : prélèvement rejeté, refusé, annulé, retourné ou remboursé ; dernière date de
création passée ; aucun mandat de prélèvement en vigueur ; mandat remplacé après l'e-mail ; facture annulée chez
Qonto ; création refusée par Qonto ; montant différent. L'alerte cite le motif donné par la banque et demande un
traitement à la main (contact de l'association, demande de virement, marquage payé dans Qonto). L'association
n'est informée que par sa banque. Une facture réglée par virement reste « envoyée » dans la plateforme.

### 7.2 Non encore déployé : le classement des motifs

`BillingDebitFailureClassifier`, d'après le tableau des motifs de Julian du 10 décembre 2026. Le code de motif ISO
donné par la banque est lu d'abord, le groupe de motif de Qonto à défaut. Le sens réel de ces motifs n'a jamais été
observé (point 13).

| Résultat chez Qonto | Motif | Suite |
|---|---|---|
| Rejeté ou retourné | MD01, AC06, ou groupe « absence de mandat » sans code (révocation) | Jamais présenté de nouveau ; « à régler par virement » ; fin du mandat de prélèvement chez Qonto (point 7.5) |
| Rejeté ou retourné | Groupe d'une cause de notre côté (configuration, éligibilité, prélèvement non activé, plafond atteint) | Nouvelle présentation non comptée (point 7.4) |
| Rejeté ou retourné | Tout autre motif (AM04, MS02, MS03, AC01, AC04, AG01, aucun) | Présentation suivante (point 7.3) |
| Remboursé | MD01 (ou groupe « absence de mandat » sans code) : prélèvement non autorisé | Jamais présenté de nouveau ; « règlement en échec », traité à la main ; affiché « À régler par virement » à l'association |
| Remboursé | Autre motif | Présentation suivante si un mandat de prélèvement est en vigueur ; sinon « à régler par virement », sans e-mail |
| Refusé ou annulé par Qonto (hors annulation demandée par CommonLink) | — | Nouvelle présentation non comptée (point 7.4) |

Chaque échec déclenche une alerte (point 11).

### 7.3 Non encore déployé : nouvelle présentation, report au 15, virement

Une facture est présentée **trois fois au plus** (`BillingDebitStore`) :

1. à la date annoncée par l'e-mail de facture ;
2. après un rejet ou un remboursement : **nouvelle présentation**, le premier jour ouvré TARGET2 au moins 10 jours
   après l'e-mail qui l'annonce (`BillingPeriod.representationDateOf`) ; e-mail 3 après un rejet (avec la demande
   d'indiquer un autre compte pour les motifs AC01, AC04 et AG01), e-mail 4 après un remboursement ;
3. si elle échoue : **report au 15**, le premier 15 au moins 10 jours après l'e-mail qui l'annonce
   (`BillingPeriod.postponementDateOf`) ; e-mail 5, qui mentionne la facture du mois prélevée le même jour s'il y en
   a une, et la date limite d'un virement anticipé (point 8.3) avec le lien vers l'écran Facturation.

Si le report échoue aussi, la facture passe **« à régler par virement »** : alerte « article 31 » (le préavis prévu
par les conditions générales est envoyé à la main, hors de la plateforme) et e-mail 6, qui demande un virement avec les
coordonnées bancaires de CommonLink et le numéro de facture en référence. La date de ce préavis est saisie plus tard par
le curateur, s'il suspend la collecte : la plateforme refuse alors une suspension moins de 15 jours après (point 9 bis).

Chaque e-mail (classe `BillingNoticeService`, e-mails envoyés par `SmtpEmailService.sendDebitNotice` et
`sendTransferDue`) est la notification préalable de la présentation qu'il annonce : il donne la date, le montant, le
compte masqué et la RUM ; les e-mails 3 et 4 donnent l'adresse finances@common-link.org pour contester le montant
(« nous ne la présenterons pas avant de vous avoir répondu »). L'avis est enregistré dans la même transaction que
l'échec (`billing_invoice_notices`), puis envoyé par le passage suivant. Avant l'envoi, la facture et le mandat de
prélèvement sont relus chez Qonto : facture payée entre-temps, elle passe « réglée » sans e-mail ; facture annulée
chez Qonto, « règlement en échec », alerte ; aucun mandat de prélèvement en vigueur à la date choisie, « à régler
par virement », alerte, sans e-mail ; un mandat signé le jour même attend le lendemain. La date est enregistrée avant
l'envoi ; un renvoi garde la même date tant qu'elle laisse 10 jours. Ensuite, le rappel et la création du prélèvement
suivent le circuit de la première présentation. Sans adresse de contact, une alerte part et l'e-mail attend.

Une facture marquée payée chez Qonto puis remboursée ou rejetée est repassée « non payée » chez Qonto par la
plateforme ; un refus de Qonto déclenche une alerte, avec un nouvel essai à chaque passage.

### 7.4 Non encore déployé : une cause qui ne vient pas de l'association

Règle de Julian du 15 décembre 2026 (code du 16 décembre 2026). Un prélèvement refusé ou annulé par Qonto, rejeté
pour une cause de notre côté, pas créé chez Qonto avant la dernière date de création, dont Qonto a refusé la
création, ou créé avec un autre montant (annulé chez Qonto), ainsi qu'une contestation levée trop tard (point 9) :
la facture est **présentée de nouveau pour le même montant**, le premier 15 au moins 10 jours après un e-mail qui
l'annonce (avis `RETRY`). Cette présentation **ne compte pas** parmi les trois et ne conduit **jamais** à une demande
de virement. L'e-mail n'impute pas la cause à l'association (« pour une raison qui ne dépend pas de vous », « Vous
n'avez rien à faire ») et mentionne la facture du mois prélevée le même jour s'il y en a une. Une alerte part à
chaque fois : une erreur durable de notre côté représente donc la facture une fois par mois, le 15.

### 7.5 Non encore déployé : révocation et nouveau mandat de prélèvement

Détail dans la fiche du mandat de prélèvement, points 8.3 et 8.4. En résumé :

- un rejet pour motif de révocation met fin au mandat de prélèvement chez Qonto au passage suivant ; les factures
  annoncées en prélèvement et pas encore prélevées passent « à régler par virement » ; un prélèvement programmé sur ce
  mandat est annulé chez Qonto s'il n'est pas déjà parti ; l'association reçoit l'e-mail 7, qui liste les factures à
  régler par virement avec les coordonnées bancaires de CommonLink ;
- à la signature d'un nouveau mandat de prélèvement, les factures encore dues et non contestées sont reprises sur
  lui : celles à régler par virement, quelle qu'en soit la raison (y compris celles dont l'e-mail de facture
  demandait un virement faute de mandat signé) ; celles non prélevées faute de mandat ou pour un mandat remplacé ;
  celles annoncées sur un autre compte. Un e-mail les annonce (une ligne par facture) et elles sont prélevées le
  premier 15 au moins 10 jours après cet e-mail, avec de nouveau trois présentations au plus. Les autres factures
  « règlement en échec » restent à la main.

## 8. Le virement

### 8.1 Les coordonnées bancaires de CommonLink

L'IBAN de CommonLink n'apparaît que sur la facture (PDF de Qonto), dans les e-mails qui demandent un virement et dans
le bloc « Régler par virement » de l'écran Facturation :

- en production : l'e-mail de facture d'une association sans mandat de prélèvement signé (point 4) ;
- non encore déployé : l'e-mail 6 (point 7.3) et l'e-mail 7 (point 7.5) ; dans ces e-mails, l'IBAN et le BIC sont
  lus chez Qonto (compte de règlement) ;
- non encore déployé : l'écran Facturation (point 10), qui lit l'IBAN et le BIC dans la configuration
  (`BILLING_TRANSFER_IBAN`, `BILLING_TRANSFER_BIC`, obligatoires en préproduction et en production : sans eux, la
  plateforme ne démarre pas), afin qu'une lecture d'écran n'appelle jamais Qonto. Ils doivent être ceux du compte
  Qonto sur lequel les factures sont payables.

La référence à indiquer est toujours le numéro de facture.

### 8.2 Le suivi des virements (non encore déployé)

`BillingTransferWatcher`. Chaque facture encore due que la plateforme n'a pas elle-même marquée payée chez Qonto est
relue chez Qonto au plus une fois par heure. Qonto rattache un virement à sa facture par le numéro de facture, ou
l'équipe finances la marque payée à la main dans Qonto. Payée chez Qonto :

- aucun prélèvement en cours : la facture passe « réglée » à la date de Qonto ;
- un prélèvement programmé : il est annulé chez Qonto, puis la facture passe « réglée » si Qonto confirme
  l'annulation ;
- un prélèvement déjà parti vers la banque : alerte « facture réglée deux fois » ; l'équipe finances rembourse le
  virement à la main une fois le prélèvement arrivé.

Le curateur ne marque jamais une facture payée dans la plateforme.

### 8.3 « Régler plus tôt par virement » (non encore déployé)

Livré le 16 décembre 2026. Une facture reportée au 15 par l'e-mail 5 peut être réglée plus tôt par virement : l'écran
Facturation affiche le bloc « Régler plus tôt par virement » avec les coordonnées bancaires de CommonLink, **jusqu'à
la date limite que l'e-mail 5 annonce**, puis plus (`BillingInvoiceDisplay.earlyTransferDeadline`). Cette date
limite est le jour ouvré qui précède le premier jour de création du prélèvement chez Qonto
(`BillingPeriod.transferDeadlineOf` : le lundi 8 mars 2027 pour un prélèvement le lundi 15 mars 2027, créé chez Qonto
à partir du 9 mars). Jusqu'à elle, la création du
prélèvement relit la facture chez Qonto et ne crée rien si elle est payée. Un virement arrivé après cette date, le
prélèvement étant déjà créé, suit le point 8.2 (annulation si possible, sinon remboursement à la main). Une
nouvelle présentation non comptée (point 7.4) n'annonce aucune date limite de virement.

## 9. La contestation (non encore déployée)

Classes : `BillingContestService`, `BillingContestStore`, `BillingContestDeadlines`, `AdminAssociationBillingController` ;
table `billing_invoice_contests` (migration V125). Une contestation du montant est traitée comme une réclamation au
sens de l'article 36 des conditions générales (décision de Julian du 17 décembre 2026).

L'association conteste le montant d'une facture en écrivant à finances@common-link.org (adresse donnée par les
e-mails 3 et 4 et par celui du point 7.4). La contestation est posée par un **curateur** (rôle curateur ou
administrateur, vérifié par le serveur) depuis la carte « Factures CommonLink » de la fiche de l'association, dans
l'espace de vérification : la liste des factures de l'association (mois, numéro, montant, statut et sa raison, date
annoncée, contestation), avec par facture contestable un bouton « Contestation en cours », par facture contestée un
bouton « Reprendre », chacun confirmé dans une fenêtre ; après une contestation dont le prélèvement était déjà parti
vers la banque, la carte le signale. Ces boutons appellent
`/api/admin/associations/{id}/billing/invoices/{invoiceId}/contest` et `…/resume` ; la liste est lue sous
`/api/admin/associations/{id}/billing/invoices` ; la règle de ce qui peut être contesté est celle du serveur, qui
refuse tout autre cas.

**Ce que le curateur saisit (17 décembre 2026).** Les mêmes contrôles sont faits à l'écran et au serveur :

- à la contestation, « Message de l'association envoyé le » : date obligatoire, pas postérieure à aujourd'hui (heure de
  Paris) ;
- à la reprise, « Réponse donnée à l'association » : texte obligatoire, 500 caractères au plus. La plateforme le
  conserve, mais ne l'envoie pas : la réponse elle-même se fait hors de la plateforme.

**Historique.** Chaque contestation est une ligne de `billing_invoice_contests`, **jamais effacée** : date d'envoi du
message, date de la contestation et curateur, puis date de la levée, curateur et réponse. Elle est écrite dans la même
opération que le changement de la facture. Une facture peut être contestée plusieurs fois, avec une seule contestation
en cours à la fois (garanti par la base de données). La facture elle-même ne porte que la contestation en cours,
effacée à la levée. La carte affiche sous chaque facture toutes ses contestations, de la plus ancienne à la plus
récente. Chaque contestation et chaque levée est aussi écrite dans le journal d'exploitation (identifiants du curateur
et de la facture, jamais la réponse). Rien n'est écrit au journal de conformité : une réclamation n'est pas un contrôle
LCB-FT. Une facture contestée avant la migration V125 n'a pas de ligne d'historique : elle peut être reprise, mais la
réponse saisie n'est alors pas conservée (la date du message est inconnue et n'est pas inventée) ; la contestation
n'ayant jamais été en production, seul l'environnement de préproduction peut être concerné.

**Délais de l'article 36 : affichés, jamais contrôlés.** Pour la contestation en cours, la carte affiche deux dates
calculées par le serveur à partir du jour d'envoi du message : « Accusé de réception au plus tard le » (10 jours
ouvrables : du lundi au samedi, hors les onze jours fériés nationaux ; les jours fériés propres à l'Alsace-Moselle et à
l'outre-mer ne sont pas pris en compte) et « Réponse au plus tard le » (2 mois). Aucune alerte ne part à l'approche ni
au passage de ces dates, rien n'est bloqué, et la plateforme ne sait pas si l'accusé de réception a été envoyé : le
curateur ne le saisit nulle part.

**Effet.** Une facture envoyée et non réglée peut être contestée ; une facture pas encore envoyée ou déjà réglée ne le
peut pas. Tant qu'elle est contestée : aucun prélèvement n'est créé, aucun rappel ni e-mail d'avis n'est envoyé, et un
prélèvement programmé est annulé chez Qonto par le passage suivant. Un prélèvement déjà parti vers la banque suit son
cours, avec une alerte (si la contestation est fondée, remboursement par virement à la main). Un virement reçu
pendant la contestation règle quand même la facture ; elle reste alors contestée jusqu'à ce que le curateur saisisse la
réponse, sans autre effet. L'association lit « Contestée » sur son écran, ou « Réglée » si la facture est payée.

À la levée, la facture reprend là où elle en était. Levée le jour du rappel du prélèvement annoncé ou après, la
facture ne peut plus être prélevée à temps : elle est présentée de nouveau comme au point 7.4 (avis `RETRY`, non
comptée, jamais de virement), avec une alerte.

## 9 bis. La suspension pour impayé (non encore déployée)

Classes : `BillingSuspensionService`, `BillingSuspensionStore`, `BillingTransferDueReader`,
`BillingSuspensionNoticeService`, `AdminAssociationBillingSuspensionController` ; tables `billing_suspensions`
(migration V124) et `billing_suspension_notices` (migration V125). Livrée le 16 décembre 2026, complétée le 17 décembre
2026 d'après les réponses de Julian du même jour : préavis contrôlé, e-mails à l'association, règle de levée, textes.

**Décision.** La suspension est décidée par un **curateur** (rôle curateur ou administrateur, vérifié par le
serveur), jamais par la plateforme, depuis la carte « Factures CommonLink » de la fiche de l'association : bouton
« Suspendre pour impayé », confirmé dans une fenêtre avec la **date du préavis** et un **motif**, obligatoires tous les
deux (motif : 500 caractères au plus ; mêmes contrôles à l'écran et au serveur). Le serveur la refuse si une suspension
est déjà en vigueur, ou si aucune facture de l'association n'est « à régler par virement » au sens de l'écran de
l'association (point 10 ; une facture contestée ne compte pas).

**Préavis de l'article 31.** Il reste envoyé à la main (point 7.3). Au moment de suspendre, le curateur saisit
« Préavis envoyé le » : le serveur refuse une date future, et toute suspension **moins de 15 jours après le préavis**
(jours calendaires, heure de Paris : un préavis du 1er mars permet une suspension à partir du 16 mars ;
`BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS`). Cette date est enregistrée avec la suspension, inscrite au journal de
conformité, affichée sur la carte et citée dans l'e-mail de suspension. Elle est déclarée par le curateur : la
plateforme ne vérifie ni que le préavis est bien parti, ni son contenu, ni qu'il est postérieur au passage de la
facture en « à régler par virement », ni qu'il porte sur ces factures. Pour aider le curateur, la carte indique, pour
chaque facture « à régler par virement », depuis quand elle l'est
(`billing_invoices.to_pay_by_transfer_since`, posée à chaque passage en « à régler par virement » ou en « règlement en
échec » ; pour une facture envoyée avec un virement annoncé, la date d'envoi ; pour une facture passée « à régler par
virement » avant la migration V124, aucune date n'est affichée). La carte affiche aussi la suspension en vigueur :
depuis quand, par quel curateur (adresse électronique), la date du préavis et le motif.

**Effet.** Le même que celui d'une révocation du mandat de prélèvement : les dons aux campagnes de l'association sont
refusés (bouton de don du widget et de la page publique, création de tout don), aucune campagne ne peut être publiée
(refus enregistré au journal des refus avec le motif `BILLING_SUSPENDED`), et les campagnes gardent leur statut.

**Ce que l'association reçoit et voit.** Le mot « impayé » n'apparaît ni dans ses e-mails ni sur ses écrans, et le
motif du curateur ne lui est jamais communiqué. Les textes sont ceux de Julian du 17 décembre 2026 ; les variantes de
l'e-mail de suspension pour une seule facture et pour une facture reprise sur un nouveau mandat sont les nôtres, à
relire par lui.

- **E-mail de suspension**, à son adresse de contact, objet « La collecte de vos campagnes est suspendue » : date du
  préavis, date de la suspension, numéros des factures qui restent à régler, dons qui ne sont plus acceptés, lien vers
  l'écran Facturation et adresse finances@common-link.org. Les factures citées sont celles qui sont dues quand l'e-mail
  part (au sens de « rien n'est dû », ci-dessous). Si toutes sont « à régler par virement », il renvoie aux coordonnées
  du virement ; si l'une d'elles vient d'être reprise sur un nouveau mandat de prélèvement, il dit seulement que la
  collecte reprend dès leur règlement.
- **E-mail de levée**, objet « La collecte de vos campagnes reprend », après une levée à la main ou automatique.
- **Encadré**, tant que dure la suspension, en tête du bloc « Comment vous payez » de l'écran Facturation et de l'onglet
  « Mandat de prélèvement » du profil : « Collecte de vos campagnes suspendue depuis le {date}. Elle reprend dès que vos
  factures dues sont réglées. » Puis, si une facture est « à régler par virement » : « Coordonnées du virement dans le
  détail de chaque facture. » ; sinon, si les factures reprises sur un nouveau mandat de prélèvement ont une seule et
  même date de prélèvement déjà annoncée : « Elles seront prélevées le {date}. » ; sinon, pas de deuxième ligne. Rien
  n'est affiché à la levée.
- **Fenêtre de publication** d'une campagne : « Votre collecte est suspendue : vous pourrez publier dès que vos factures
  dues seront réglées. »

**Envoi des e-mails.** Chaque e-mail est mis en file dans la même opération que la suspension ou la levée, puis envoyé
par le balayage de facturation suivant (toutes les heures en production, 15 minutes ailleurs), après le passage de
prélèvement et indépendamment de lui : il part même si les prélèvements sont désactivés ou si Qonto est injoignable.

| E-mail | N'est jamais envoyé (annulé) | Attend le balayage suivant |
|---|---|---|
| Suspension | la suspension est déjà levée | aucune adresse de contact (alerte) ; plus aucune facture due alors que la suspension est en vigueur (alerte) ; échec de l'envoi (alerte) |
| Levée | l'e-mail de suspension n'est jamais parti ; ou la collecte reste arrêtée pour une autre raison : mandat de prélèvement révoqué, association suspendue par la conformité, nouvelle suspension pour impayé | l'e-mail de suspension n'est ni parti ni annulé ; aucune adresse de contact (alerte) ; échec de l'envoi (alerte) |

Un e-mail refusé par la messagerie est renvoyé à chaque balayage, et l'équipe finances en est alertée
(`BILLING_SUSPENSION_NOTICE_WAITING`, point 11) : tant que la messagerie refuse, l'association est suspendue sans avoir
reçu l'e-mail, et seul l'encadré l'en informe. Un message accepté par la messagerie puis rejeté plus loin (adresse
inexistante, par exemple) n'est pas détecté. Comme pour les autres e-mails, un doublon reste possible si la plateforme s'arrête entre l'envoi et son
enregistrement. Un e-mail de levée annulé n'est pas renvoyé plus tard, quand l'autre raison cesse.

**Levée.** À la main par un curateur, bouton « Lever la suspension », motif obligatoire, même si des factures restent dues
(par exemple après un accord sur un échéancier ; refusée s'il n'y a pas de suspension en vigueur) ; ou
**automatiquement** par le passage de prélèvement dès que **plus rien n'est dû**, avec une alerte
`BILLING_SUSPENSION_LIFTED` (point 11). Une levée à la main ne déclenche pas d'alerte. « Plus rien n'est dû »
(`BillingTransferDueReader.isDue`) veut dire :

- aucune facture « à régler par virement » ;
- et aucune facture **reprise sur un nouveau mandat de prélèvement** (point 7.5) et pas encore réglée, quel que soit son
  état : en attente de son e-mail, annoncée, en cours de prélèvement ou de nouveau en échec.

Ne comptent pas : une facture contestée, une facture que Qonto ne tient plus pour payable, une facture du mois qui
attend simplement sa première présentation ou une nouvelle tentative sur le mandat de prélèvement pour lequel elle a été
émise. Contester la dernière facture due lève donc la suspension au passage suivant ; la levée de cette contestation ne
suspend pas de nouveau la collecte (une nouvelle décision du curateur est nécessaire).

La levée automatique n'a lieu que lorsque le passage de prélèvement s'exécute (à chaque balayage,
`BILLING_INVOICE_SWEEP_DELAY`) : ni quand le balayage ou les prélèvements sont désactivés
(`app.billing.debit.enabled=false`), ni quand la connexion Qonto de CommonLink est inutilisable au début du passage. Le
motif d'une levée automatique est absent du journal (pas de motif saisi) : la cause `AUTOMATIC` en tient lieu.

**Nouveau mandat de prélèvement signé pendant la suspension.** Les factures dues sont reprises en prélèvement
(point 7.5), mais la suspension **ne se lève pas** : elle dure jusqu'à leur règlement, sauf décision du curateur. Les
factures reprises repartent à la première présentation : un cycle complet recommence (présentation, nouvelle
présentation, report, puis virement), et la suspension dure pendant tout ce cycle. Une alerte
`BILLING_MANDATE_SIGNED_WHILE_SUSPENDED` part à l'équipe finances, une fois par mandat, avec les factures reprises, même
s'il n'y en a aucune. L'e-mail de signature ne dit « La collecte de vos campagnes reprend. » que si la collecte avait été
arrêtée par une révocation et qu'aucune suspension pour impayé n'est en vigueur. À l'inverse, tant que rien n'est
suspendu, la signature d'un nouveau mandat de prélèvement fait sortir les factures reprises de « à régler par virement » :
s'il n'en reste pas d'autre, le curateur ne peut pas suspendre pendant ce nouveau cycle, même si le préavis est parti
(point 13).

**Traçabilité.** Chaque suspension et chaque levée est écrite au **journal de conformité**
(`BILLING_SUSPENSION_DECIDED` : curateur, motif, date du préavis, factures « à régler par virement » à cette date avec
leur numéro et depuis quand ; `BILLING_SUSPENSION_LIFTED` : cause `MANUAL` avec le curateur et son motif, ou `AUTOMATIC`
sans acteur), dans la même transaction que la suspension ou la levée. En base, chaque suspension est une ligne de
`billing_suspensions` (date, curateur, motif, date du préavis ; à la levée : date, cause, curateur et motif d'une levée à
la main), jamais effacée : l'historique des suspensions d'une association est conservé. Une seule suspension peut être en
vigueur par association (index unique partiel). Chaque e-mail est une ligne de `billing_suspension_notices` (envoyé le,
ou annulé le), jamais effacée ; la raison d'une annulation n'est écrite qu'au journal d'exploitation.

## 10. L'écran Facturation de l'association (non encore déployé)

`AssociationBillingController` (`/api/association/billing`), `AssociationBillingService`, `BillingInvoiceDisplay`.
Livré le 15 décembre 2026 (lecture) et le 16 décembre 2026 (écran).

- L'association ne voit que **ses** factures (contrôle d'appartenance par le compte connecté), et seulement celles
  qui lui ont été envoyées : jamais une facture en cours de calcul ou d'émission, ni une facture bloquée, ni une
  facture que Qonto ne tient plus pour payable.
- Pour chacune : le statut affiché, calculé à chaque lecture par une seule règle (« Prélèvement prévu le »,
  « Prélèvement envoyé le », « Réglée le », « Refusé, nouvelle tentative le », « Remboursé par votre banque, nouvelle
  tentative le », « Reporté au prélèvement du », « Refusé », « Remboursé par votre banque », « Reporté au prochain
  prélèvement » (nouvelle présentation non comptée pas encore annoncée), « À régler par virement », « Contestée ») ; le détail des lignes et des dons de chaque ligne ; le PDF conservé.
- L'estimation du mois en cours, la date de la prochaine facture et celle du prochain prélèvement.
- Les coordonnées bancaires de CommonLink seulement pour une facture « à régler par virement », et pour une facture
  reportée par l'e-mail 5 jusqu'à sa date limite (point 8.3).

## 11. Les alertes

Classe : `TechnicalAlertService`. Chaque alerte part à la boîte technique (`app.technical.notification-email`) ; si
cette adresse n'est pas configurée, aucune alerte n'est envoyée, pas même à l'équipe finances. Chaque alerte de
règlement donne l'association, le numéro de facture, le montant, ce qui s'est passé et la prochaine étape ; jamais
un IBAN, une adresse électronique ni un SIREN. Les alertes de suspension suivent le même modèle, sans numéro de facture
quand elles ne portent pas sur une facture.

Sont **aussi envoyées à l'adresse des finances**, quand elle est configurée et distincte de la boîte technique :

| Alerte | Objet | État |
|---|---|---|
| `BILLING_DEBIT_NOT_PRESENTED` | Prélèvement de facture non présenté | En production |
| `BILLING_DEBIT_FAILED` | Prélèvement de facture rejeté | En production |
| `BILLING_DEBIT_REVERSED` | Prélèvement de facture retourné ou remboursé | En production |
| `BILLING_DEBIT_DUPLICATE_CANCELED` | Prélèvement de facture en double annulé | En production |
| `BILLING_INVOICE_TRANSFER_DUE` | Facture à régler par virement : article 31 | Non encore déployé |
| `BILLING_DEBIT_TRANSFER_OVERLAP` | Facture réglée deux fois : virement reçu, prélèvement déjà parti | Non encore déployé |
| `BILLING_SUSPENSION_LIFTED` | Suspension pour impayé levée automatiquement, plus rien n'étant dû ; dit si la collecte est rétablie ou reste arrêtée pour une autre raison, et si l'e-mail de levée part à l'association (point 9 bis) | Non encore déployé |
| `BILLING_MANDATE_SIGNED_WHILE_SUSPENDED` | Nouveau mandat de prélèvement signé pendant une suspension pour impayé : factures reprises (numéro, montant) ; le curateur décide de lever ou non (point 9 bis) | Non encore déployé |
| `BILLING_SUSPENSION_NOTICE_WAITING` | E-mail de suspension ou de levée en attente : aucune adresse de contact, aucune facture due à citer, refus de la messagerie, ou erreur inattendue de la plateforme (point 9 bis) | Non encore déployé |

Les autres alertes de la facturation (calcul en échec, dons antérieurs non facturés, facture en attente ou bloquée,
connexion Qonto inutilisable, facture électronique refusée, report de la date annoncée, prélèvement en attente,
échecs techniques) ne vont qu'à la boîte technique. Une alerte n'est pas une relance : une facture qui reste
« règlement en échec » n'en déclenche pas de nouvelle.

## 12. Conservation

**Ce que fait le code.** Aucune fonction de la plateforme ne supprime une facture, ses lignes, la liste de ses dons,
son PDF, un prélèvement, un rappel, un e-mail d'avis, une contestation, une suspension ni un e-mail de suspension. Les
lignes, la liste des dons et le PDF ne sont jamais
modifiés. L'état de la facture, en revanche, est **remplacé sans historique** à chaque étape (statut, date de
paiement effacée après un échec, motif d'échec ou de virement effacé au règlement, marquage payé chez Qonto effacé
après un remboursement, contestation en cours effacée de la facture à sa levée) : la trace du règlement est portée par les prélèvements,
une ligne par présentation, et par les e-mails d'avis, avec leur date d'envoi ; celle des contestations par leur
historique (point 9). Les liens entre ces tables et vers l'association n'autorisent aucune suppression en cascade : la base de données
refuse la suppression d'une association qui a une facture. Le dernier statut, le groupe et le code de motif de Qonto sont
gardés sur chaque prélèvement ; la date d'envoi de chaque e-mail est enregistrée. Qonto conserve de son côté la facture
qu'il a numérotée. Deux textes libres saisis par un curateur sont conservés et peuvent nommer une personne : le motif
d'une suspension ou de sa levée, et la réponse à une contestation.

**Ce qui n'est pas fait.** Aucune suppression n'intervient : ces données sont conservées **sans limite de durée**. Le
17 décembre 2026, Julian a retenu une durée de dix ans à compter de la clôture de l'exercice pour les factures et les
échanges liés à leur règlement ; aucune suppression à cette échéance n'est construite (point 13).

## 13. Ce qui reste ouvert

| Point | État |
|---|---|
| Déploiement de la partie 2 | Les points 7.2 à 7.5, 8.2, 8.3, 9, 9 bis et 10, les e-mails 3 à 7 et ceux de la suspension pour impayé sont livrés sur une branche non fusionnée (migrations V120 à V125). Jusqu'à leur déploiement, tout échec se traite à la main (point 7.1). Le lien vers l'écran Facturation de l'e-mail de facture ne doit pas partir en production avant l'écran. |
| Prélèvements réels | Aucun prélèvement n'a encore été présenté à une banque (premier prévu le 15 janvier 2027) : l'environnement de test de Qonto n'en présente aucun. Le sens réel des motifs de rejet, les délais réels d'encaissement et le rattachement automatique d'un virement à sa facture par Qonto n'ont jamais été observés, pas plus que l'absence de tout e-mail de Qonto à l'association. |
| Facture électronique | L'envoi par le réseau de la facture électronique n'existe pas dans l'environnement de test de Qonto : **il n'a jamais été éprouvé**. La plateforme sait seulement que Qonto l'a accepté, pas que l'association l'a reçu, et un refus du réseau n'est pas suivi. |
| Remboursement d'un don | Un don confirmé puis remboursé ou contesté chez le prestataire de paiement reste dans la base de la facture : il n'est ni retiré ni déduit d'une facture suivante, alors que l'article 22 des conditions générales annonce une régularisation sur la facture suivante. À traiter à la main ; sprint séparé. |
| Suspension pour impayé | Livrée, non déployée (point 9 bis). Le préavis de l'article 31 reste envoyé à la main ; la plateforme contrôle les 15 jours à partir de la date que le curateur déclare, sans pouvoir vérifier que le préavis est parti, ni qu'il suit le passage de la facture en « à régler par virement ». La levée automatique attend le passage de prélèvement (pas de levée quand les prélèvements sont désactivés ou la connexion Qonto inutilisable). Tant que rien n'est suspendu, chaque nouveau mandat de prélèvement signé relance un cycle complet de présentations, pendant lequel le curateur ne peut pas suspendre : à signaler à Julian. La remise en ligne d'une campagne mise en pause (par l'interface de programmation, sans écran) et sa remise en ligne depuis l'espace d'administration (qui ne met plus en ligne une campagne en brouillon) sont refusées pendant la suspension, sans entrée au journal de conformité (point 8.1 de `mandat-prelevement-sepa.md`). |
| Contestation à l'écran | Côté curateur, livrée (non déployée) : carte « Factures CommonLink » de la fiche de l'association (point 9). L'association n'a pas de bouton de contestation : elle écrit à finances@common-link.org. Les délais de l'article 36 sont affichés au curateur, sans alerte ni blocage ; l'envoi de l'accusé de réception n'est pas enregistré, et la réponse conservée est celle que le curateur saisit. La plateforme ne tient pas de registre des autres réclamations. |
| Historique du règlement | Non livré : le détail d'une facture à l'écran n'affiche pas l'historique « Suivi du règlement » (présentations, échecs, e-mails). L'état de la facture est remplacé sans historique à chaque étape ; seuls les prélèvements et les e-mails d'avis en gardent la trace (point 12). |
| Date limite du virement anticipé | Julian a proposé le 10 mars 2027 pour un prélèvement le 15 mars 2027 ; le code retient le 8 mars (jour ouvré avant la création du prélèvement chez Qonto, le 9 mars), le 10 mars tombant après cette création. Accepté par Julian le 17 décembre 2026 ; à revoir au premier prélèvement réel, le 15 janvier 2027. |
| Traitement à la main | Restent à la main : une facture bloquée (ni réémise ni remplacée par la plateforme) ; une facture que Qonto ne tient plus pour payable ; un remboursement pour prélèvement non autorisé (MD01) ; un virement reçu alors que le prélèvement est parti (remboursement du virement) ; le marquage payé dans Qonto d'un virement que Qonto n'a pas rattaché. |
| Mentions de retard | La facture de Qonto imprime les mentions de retard des réglages de l'organisation Qonto, que la plateforme n'envoie pas ; leur conformité à l'article 23 des conditions générales dépend de ces réglages. Aucun calcul de pénalité dans la plateforme. |
| Conservation | Durée de dix ans après la clôture de l'exercice retenue par Julian le 17 décembre 2026 pour les factures ; aucune suppression construite (point 12), reportée sans urgence. |

## 14. Éléments de preuve

Les éléments de preuve (classes de test, parcours complets exécutés sur une vraie base PostgreSQL, recettes dans
l'environnement de test de Qonto des 9 et 10 décembre 2026) sont décrits au point 11 de la fiche
`mandat-prelevement-sepa.md`, qui couvre le calcul, l'émission, l'envoi, le prélèvement, les échecs, le virement, la
contestation, la fin du mandat de prélèvement et la reprise des factures dues. Pour les ajouts du 17 décembre 2026
(points 9 et 9 bis), sont couverts par des tests (`BillingSuspensionServiceTest`, `BillingSuspensionStoreTest`,
`BillingSuspensionNoticeServiceTest`, `BillingTransferDueReaderTest`, `BillingContestServiceTest`,
`BillingContestStoreTest`, `BillingContestDeadlinesTest`, `SmtpEmailServiceTest`) : les 15 jours du préavis, les règles de
levée, d'envoi et d'annulation des e-mails et leurs textes, l'historique des contestations et les délais de
l'article 36. Sont exécutés sur une vraie base PostgreSQL, avec la migration V125 (`BillingSuspensionSchemaPostgresTest`,
`BillingDebitPostgresTest`) : les contraintes des nouvelles tables, deux contestations successives d'une même facture, et
le parcours suspension, nouveau mandat de prélèvement, suspension maintenue, prélèvement réglé, levée et e-mails. Recette restant à faire dans
l'environnement de test de Qonto : repasser une facture « non payée » (`unmark_as_paid`).
