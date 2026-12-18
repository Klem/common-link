# Vérification obligatoire de l'association avant l'ouverture d'une collecte de dons

**Fiche de contrôle — dispositif de lutte contre le blanchiment de capitaux et le financement du terrorisme (LCB-FT)**

| | |
|---|---|
| **Entité** | CommonLink |
| **Nature du document** | Fiche descriptive d'un contrôle mis en place, destinée à la commission juridique |
| **Responsabilité concernée** | Entrée en relation d'affaires et vérification de l'identité du client *(responsabilité n° 3 du dispositif interne, épique E3)* |
| **Référence de suivi interne** | Tâche Asana n° `1216210976716069` — « Durcir le verrou verified=true avant publishCampaign » |
| **Lien de suivi** | https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716069 |
| **Priorité assignée** | P0 (la plus élevée) |
| **Date de correction** | 5 août 2026 |
| **État** | Corrigé et vérifié par contrôles automatisés. Non encore déployé — la mise en production de la plateforme est conditionnée à l'achèvement de l'ensemble du dispositif. |
| **Rédacteur** | Équipe technique CommonLink |

---

## 1. Avertissement sur la portée de ce document

Ce document décrit **un seul contrôle**, portant sur un seul point du parcours d'une association
sur la plateforme.

Le dispositif LCB-FT de CommonLink est organisé en six responsabilités, dont celle-ci ne constitue
qu'un élément. Les cinq autres — désignation des responsables, classification des risques,
gel des avoirs, surveillance des opérations atypiques et déclaration, conservation des documents
et rapport annuel — sont **planifiées et non encore réalisées** à la date de ce document. Leur
état d'avancement fait l'objet d'un suivi distinct.

Aucune conclusion sur la conformité globale du dispositif ne peut être tirée de la présente fiche.

## 2. Le risque constaté

Une association dont le dossier d'identification n'avait pas été validé par CommonLink pouvait
**ouvrir une collecte de dons auprès du public**.

Autrement dit, la vérification de l'identité et de l'existence juridique de l'association, qui
conditionne l'entrée en relation d'affaires, pouvait se trouver contournée au moment précis où
l'association commençait à solliciter des fonds.

Ce constat a été établi le 5 août 2026 lors d'un examen du parcours d'ouverture de collecte, mené
dans le cadre de la préparation du dispositif LCB-FT. Il n'a pas été signalé par un tiers et n'a
donné lieu à aucun incident : la plateforme n'encaisse aucun don réel à ce jour.

## 3. Pourquoi ce risque existait

Le parcours d'une association sur la plateforme comporte plusieurs étapes successives, chacune
conditionnée par la précédente :

1. dépôt du dossier d'identification et validation par CommonLink ;
2. signature du mandat fiscal, qui exige que le dossier soit validé ;
3. mise en place du moyen d'encaissement bancaire, qui exige que le mandat soit signé ;
4. ouverture d'une collecte de dons.

À la dernière étape, la plateforme vérifiait uniquement que le moyen d'encaissement bancaire était
en place. Ce contrôle **semblait suffisant** : puisque le moyen d'encaissement suppose le mandat,
et le mandat suppose la validation du dossier, une association arrivée à cette étape avait
nécessairement été validée.

Ce raisonnement comportait une faille. Chaque condition n'était vérifiée **qu'au moment où
l'étape correspondante était franchie**, et jamais réexaminée ensuite. Une association dont la
validation était retirée après coup — parce qu'une pièce se révélait irrégulière, parce que le
dossier était réexaminé, ou parce qu'une information nouvelle remettait en cause la décision
initiale — conservait donc la possibilité d'ouvrir une collecte, sur la seule base d'étapes
franchies antérieurement.

En résumé : la vérification était exigée **en amont du parcours**, mais plus **au moment de l'acte**
qui expose le public.

## 4. Le contrôle mis en place

L'ouverture d'une collecte est désormais **refusée** tant que le dossier d'identification de
l'association n'est pas validé. Le refus intervient quel que soit l'état des étapes antérieures,
et notamment quel que soit l'état du moyen d'encaissement bancaire.

Limite constatée le 16 décembre 2026 : jusqu'au déploiement de la facturation partie 2, une campagne
en brouillon peut encore être mise en ligne depuis l'espace d'administration, réservé au curateur et
sans écran, sans passer par ce contrôle ni par les autres conditions de publication. Corrigé, non
encore déployé : l'administration ne remet plus en ligne qu'une campagne mise en pause ; une campagne
en brouillon n'est publiée que par son association, après tous les contrôles.

Trois caractéristiques de ce contrôle méritent d'être soulignées devant la commission.

**Il est réévalué à chaque tentative.** Le contrôle ne consulte pas une décision antérieure mais
vérifie l'état du dossier au moment même de la demande d'ouverture. Un retrait de validation prend
donc effet immédiatement sur la capacité à ouvrir une collecte, sans intervention manuelle.

**Il est appliqué en deux endroits indépendants.** Le bouton d'ouverture de collecte est désactivé
dans l'interface de l'association, et la demande est également refusée par le serveur si elle lui
parvient malgré tout. Cette double application répond à un principe interne selon lequel toute
action de l'utilisateur doit être considérée comme pouvant être rejouée en contournant l'interface.
Un utilisateur techniquement averti ne peut donc pas obtenir l'ouverture d'une collecte en
contournant l'affichage.

**Il est indépendant des autres conditions.** Le contrôle ne s'appuie sur aucun raisonnement
indirect. Il examine directement l'état de validation du dossier. C'est précisément l'absence
d'un tel examen direct qui avait créé la faille décrite au point 3.

L'interface a par ailleurs été corrigée sur un point connexe : l'état du dossier
d'identification y était présenté comme une information indicative, sans effet sur la possibilité
d'ouvrir une collecte. Il est désormais présenté comme une condition bloquante, ce qui reflète la
règle réellement appliquée.

### 4.1 Complément du 21 août 2026 — deux conditions d'ouverture supplémentaires

Le 17 août 2026, deux conditions qui étaient présentées à l'association comme des recommandations
sont devenues des conditions bloquantes de l'ouverture d'une collecte :

| Condition | Règle appliquée |
|---|---|
| Budget prévisionnel équilibré | Les deux volets — dépenses et ressources — doivent être renseignés et leur écart être inférieur à un euro. |
| Résultat attendu de la campagne | Doit être renseigné et comporter au moins vingt caractères. |

Ces deux conditions ne relèvent pas du dispositif LCB-FT : elles répondent au principe selon lequel
un donateur est sollicité au regard d'un plan chiffré et d'un résultat annoncé. Elles sont
mentionnées ici parce que la présente fiche énumère les conditions d'ouverture d'une collecte et que
cette énumération devait rester exacte.

Elles sont appliquées selon les mêmes modalités que le verrou de vérification décrit au point 4 :
dans l'interface de l'association et, indépendamment, par le serveur, avec des règles identiques de
part et d'autre — tolérance comprise, afin que l'interface ne déclare jamais publiable une campagne
que le serveur refuserait. **Le verrou de vérification du dossier d'identification est inchangé** :
ces conditions s'ajoutent à lui et ne s'y substituent en rien.

### 4.2 Complément du 6 décembre 2026 — mandat de prélèvement SEPA

Depuis le 6 décembre 2026 (non encore déployé), deux règles liées au mandat de prélèvement SEPA, par lequel l'association
autorise le paiement des factures de CommonLink, s'ajoutent aux conditions d'ouverture et de maintien
d'une collecte :

| Condition | Règle appliquée |
|---|---|
| Mandat de prélèvement en vigueur à la publication | Chaque publication d'une campagne en brouillon exige un mandat signé et non caduc (36 mois sans prélèvement) ; la remise en ligne après une pause et une transition faite par l'administration n'y repassent pas (`mandat-prelevement-sepa.md`, point 8.1). Non encore déployé (16 décembre 2026) : l'espace d'administration ne met plus en ligne qu'une campagne en pause : une campagne en brouillon n'est publiée que par son association, avec toutes les conditions de publication (point 4), et ces deux chemins refusent une remise en ligne tant que la collecte est suspendue (révocation du mandat ou impayé), sans journaliser le refus ; un mandat caduc ne les bloque pas. À défaut, la publication est refusée et le refus est journalisé (motif `DIRECT_DEBIT_MANDATE_MISSING`, voir `E6-tracage-refus-metriques-rapport-annuel.md`). Non encore déployé (16 décembre 2026) : pendant une suspension pour impayé décidée par un curateur, la publication est refusée quel que soit le mandat (motif `BILLING_SUSPENDED`) et les dons sont refusés (`facturation-commission.md`, point 9 bis). |
| Collecte suspendue après une révocation | Quand l'association révoque son mandat et qu'aucun nouveau mandat signé ne le remplace, les dons sont refusés avant tout paiement et le formulaire de don est désactivé (grisé), avec le message générique d'indisponibilité. La collecte reprend dès qu'un nouveau mandat est signé. Un mandat caduc ne suspend jamais une collecte en cours. Depuis le 7 décembre 2026 (non encore déployé), un mandat signé annulé directement chez Qonto ou auprès de la banque est traité comme une révocation une fois vu par la relecture quotidienne des mandats signés, soit au plus un jour après par défaut (`mandat-prelevement-sepa.md`, point 8.3). |

Ces règles ne relèvent pas du dispositif LCB-FT ; elles sont mentionnées ici parce que la présente
fiche énumère les conditions d'une collecte. Elles sont appliquées par le serveur. Depuis le 6 décembre
2026, l'interface de l'association les annonce aussi : l'onglet « Mandat de prélèvement » de son profil
montre l'état du mandat (non signé, signature en cours, signé, caduc, révoqué) et, après une révocation,
que la collecte est suspendue jusqu'à la signature d'un nouveau mandat ; la liste de ce qui manque avant
publication signale l'absence de mandat en vigueur (« non signé » pour un mandat jamais signé, en cours de
signature ou révoqué ; « caduc » pour un mandat caduc), avec un lien vers cet onglet. L'interface ne
décide rien : une demande envoyée sans passer par elle est refusée de la même façon par le serveur.
**Le verrou de vérification du dossier d'identification est inchangé.**

## 5. Les éléments de preuve

La correction est accompagnée de **six contrôles automatisés** ajoutés au patrimoine de tests de
la plateforme — trois portant sur le refus par le serveur, trois sur la désactivation du bouton
dans l'interface. Ces contrôles sont réexécutés à chaque modification du logiciel : si une
évolution future venait à rétablir la faille, la modification serait signalée en échec avant
d'être intégrée.

Dans tous les scénarios, le moyen d'encaissement bancaire est en place et pleinement opérationnel.
C'est le point essentiel de la démonstration : la seule condition qui change d'une ligne à l'autre
est l'état du dossier d'identification.

| État du dossier d'identification | Refus par le serveur | Bouton dans l'interface |
|---|---|---|
| Jamais soumis | Refusé — vérifié | Désactivé — vérifié |
| En cours d'examen | Refusé — vérifié | Désactivé — vérifié |
| **Refusé après examen** | **Refusé — vérifié** | **Désactivé — vérifié** |
| Validé | Ouverture autorisée | Bouton actif |

Les deux colonnes sont vérifiées **indépendamment** l'une de l'autre. Cela établit que le refus ne
repose pas sur le seul affichage : une demande qui parviendrait au serveur en contournant
l'interface serait refusée de la même manière.

Le troisième scénario est le plus significatif. Il reproduit exactement la situation du dossier
retiré après coup — une association dont la validation a été retirée alors que toutes les étapes
antérieures du parcours sont franchies — c'est-à-dire la faille décrite au point 3. Il constitue
la preuve que le contrôle traite bien le cas qui motivait la correction, et non seulement le cas
simple du dossier jamais soumis.

La dernière ligne est vérifiée par des contrôles préexistants, non ajoutés à cette occasion : elle
établit que la correction n'empêche pas une association régulièrement validée d'ouvrir une
collecte.

L'ensemble des contrôles automatisés de la plateforme a été exécuté après la correction, sans
régression sur les fonctionnements existants.

## 6. Ce que ce contrôle ne couvre pas

Cette précision est apportée pour éviter toute lecture extensive de la présente fiche.

Ce contrôle garantit qu'une collecte ne peut s'ouvrir sans validation préalable du dossier de
l'association. **Il ne porte ni sur le contenu de cette validation, ni sur les autres obligations
du dispositif.** En particulier, il ne couvre pas :

- la **vérification automatique de l'existence juridique** de l'association auprès des registres
  publics — *l'extension de portée annoncée ici est traitée depuis par la fiche E3 — Contrôle des
  registres publics d'associations* ; le déclenchement reste à la main d'un opérateur, choix
  délibéré, et aucune reconsultation programmée n'est en place ;
- l'**identification des bénéficiaires effectifs** de l'association — *formalisée depuis par la
  fiche E3 — Identification des bénéficiaires effectifs d'une association* ;
- le **contrôle des mesures de gel des avoirs**, ni sur l'association, ni sur ses représentants,
  ni sur les donateurs — *traité depuis par les fiches de l'épique E4* ;
- la **surveillance des opérations atypiques** et la déclaration de soupçon ;
- la **conservation** des pièces justificatives et le **rapport annuel** d'activité.

Chacun de ces points fait l'objet de travaux planifiés et ordonnancés, avec des dépendances
identifiées entre eux.

**Suivi des travaux restants.** Les éléments ci-dessus qui restent à réaliser sont suivis dans le
référentiel interne de gestion de projet aux références suivantes.

| Travail restant | Lien de suivi |
|---|---|
| Surveillance des opérations atypiques et déclaration de soupçon *(épique E5)* | [1216210853624511](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624511) · [1216210853624512](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624512) · [1216210853624513](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624513) · [1216210853624514](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624514) |
| Conservation des pièces justificatives et rapport annuel *(épique E6)* | [1216210853624518](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624518) · [1216210853624517](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624517) · [1216210853624520](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624520) |
| Traçage des refus d'ouverture de collecte et métriques du rapport annuel — **porte de mise en production** | [1217152626184665](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1217152626184665) |
| Reconsultation périodique programmée des registres publics | *Aucune tâche de suivi identifiée dans le référentiel de projet* |

## 7. Situation de ce contrôle dans le dispositif d'ensemble

| Responsabilité du dispositif | État au 5 août 2026 |
|---|---|
| 1 — Désignation des responsables et cloisonnement des accès | Planifié |
| 2 — Classification des risques et procédures écrites | Planifié — la rédaction des documents conditionne les développements correspondants |
| **3 — Entrée en relation et vérification de l'association** | **Ce contrôle est réalisé. Les autres composantes de cette responsabilité sont planifiées.** |
| 4 — Gel des avoirs | Planifié — chantier prioritaire suivant |
| 5 — Surveillance des opérations atypiques et déclaration | Planifié |
| 6 — Conservation des documents et rapport annuel | Planifié |

Il est à noter qu'une partie des travaux planifiés est **conditionnée à la remise de documents
non techniques** : la désignation signée des responsables, la classification des risques validée,
les procédures écrites, et le contrat encadrant le recours aux diligences d'un prestataire tiers.
Les développements correspondants ne peuvent être engagés avant, sous peine de transcrire dans le
logiciel des règles qui n'auraient pas été arrêtées.

## 8. Éléments de traçabilité

La correction est enregistrée dans l'historique des modifications du logiciel, sur une ligne de
développement dédiée au dispositif LCB-FT. Elle comprend la modification du contrôle côté serveur,
celle de l'interface, et les six contrôles automatisés décrits au point 5.

Le raisonnement exposé au point 3 — pourquoi la vérification indirecte par les étapes antérieures
était insuffisante — a été documenté au sein même du logiciel, à l'endroit où le contrôle
s'applique. L'objectif est qu'une évolution ultérieure ne supprime pas ce contrôle en le jugeant
redondant avec les conditions déjà vérifiées en amont du parcours. C'est cette apparence de
redondance qui avait produit la faille.

---

*Document établi le 5 août 2026, complété le 21 août 2026 (point 4.1 — deux conditions d'ouverture supplémentaires, hors dispositif LCB-FT) et le 6 décembre 2026 (point 4.2 — mandat de prélèvement SEPA, hors dispositif LCB-FT : les deux règles, leur périmètre — publication d'une campagne en brouillon — et l'interface de l'association qui les annonce). Une fiche de même nature sera produite pour chaque contrôle du
dispositif LCB-FT au fur et à mesure de sa réalisation.*
