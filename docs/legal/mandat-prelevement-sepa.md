# Mandat de prélèvement SEPA de l'association au profit de CommonLink

**Fiche de contrôle — hors dispositif LCB-FT (voir avertissement au point 1)**

| | |
|---|---|
| **Entité** | CommonLink |
| **Nature du document** | Fiche descriptive d'un dispositif mis en place, destinée à la commission juridique |
| **Rattachement** | Aucun — le mandat de prélèvement sert au règlement de la commission de CommonLink par l'association ; il ne relève d'aucune des six responsabilités du dispositif LCB-FT |
| **Date de rédaction** | 6 décembre 2026 |
| **État** | **En production** (branche du sprint facturation partie 1, livrée avant le 14 décembre 2026) : la signature, la conservation (sans suppression à l'échéance, point 9), le remplacement et la révocation du mandat, et ses deux verrous (publication, collecte) ; le calcul mensuel des factures de CommonLink (8 décembre 2026), leur émission chez Qonto et leur envoi à l'association (9 décembre 2026), leur prélèvement, le rappel qui le précède et le suivi de son résultat (10 décembre 2026). **Non encore déployés** (14 décembre 2026, code livré sur la branche de la facturation partie 2, non fusionnée) : la nouvelle présentation d'un prélèvement rejeté ou remboursé, le report au 15, les e-mails à l'association après un échec, le suivi d'un virement et la contestation d'une facture par un curateur ; puis (15 décembre 2026, même branche) la raison de fin enregistrée pour chaque mandat de prélèvement, le bouton « Révoquer » réservé au cas où rien n'est dû, les effets d'une révocation sur les factures et l'e-mail qui l'annonce, la fin du mandat de prélèvement après un rejet pour motif de révocation, et la reprise des factures dues sur un nouveau mandat de prélèvement (points 8.3 et 8.4) ; puis (16 décembre 2026, même branche) l'écran Facturation de l'association (point 10) ; puis (16 décembre 2026, même branche) la suspension pour impayé décidée par un curateur, qui a les effets d'une révocation sur la publication et la collecte (point 8.3) ; puis (17 décembre 2026, même branche) le maintien de cette suspension après la signature d'un nouveau mandat de prélèvement, jusqu'au règlement des factures reprises (points 8.3 et 8.4). **Non livré : l'historique du règlement de chaque facture à l'écran** (point 10). Pas de fin automatique du mandat de prélèvement (réponse de Julian du 15 décembre 2026) : il reste en vigueur jusqu'à sa révocation par l'association (point 8.3) |
| **Rédacteur** | Équipe technique CommonLink |

---

## 1. Avertissement sur la portée de ce document

Le mandat de prélèvement SEPA est l'autorisation que l'association donne à CommonLink de prélever
sur son compte bancaire le montant de ses factures (la commission prévue aux conditions générales).
Il ne doit pas être confondu avec le **mandat fiscal**, par lequel l'association autorise CommonLink
à établir des reçus fiscaux en son nom (`E5-recu-fiscal-mentions.md`).

Ce document ne porte sur aucun contrôle LCB-FT et aucune conclusion sur le dispositif LCB-FT ne peut
en être tirée. Il décrit ce que la plateforme fait **à la date de rédaction**, vérifié dans le code ;
ce qui a été décidé mais n'est pas réalisé est signalé comme tel (point 10).

**Prélèvements (en production)** : chaque facture mensuelle dont l'e-mail annonce un prélèvement est
prélevée à la date annoncée, sur le mandat signé. En production, un prélèvement rejeté ou remboursé n'est jamais
présenté de nouveau automatiquement : il est signalé par une alerte et traité à la main. **Non encore déployé**
(14 décembre 2026) : un prélèvement rejeté ou remboursé par la banque de l'association est présenté de nouveau
au plus deux fois (nouvelle présentation, puis report au 15), chaque fois annoncé par un e-mail au moins dix
jours avant ; après le troisième échec, la facture est à régler par virement. Certains motifs ne sont jamais
représentés (révocation probable, remboursement non autorisé) : alerte et traitement à la
main ou demande de virement (point 10). **Non encore déployé** (16 décembre 2026, règle de Julian du 15 décembre
2026) : un prélèvement refusé ou annulé par Qonto, rejeté pour une cause de notre côté, pas créé à temps chez Qonto
ou créé avec un autre montant est présenté de nouveau le premier 15 au moins dix jours après un e-mail qui l'annonce, sans compter
parmi les trois présentations et sans jamais demander de virement (point 10). **Non encore déployé** (15 décembre 2026) : un rejet pour motif de
révocation met fin au mandat de prélèvement chez Qonto, les factures dues passent au virement et l'association en
est informée par e-mail ; à la signature d'un nouveau mandat de prélèvement, les factures encore dues sont annoncées
puis prélevées sur lui (points 8.3 et 8.4).

## 2. Les acteurs

| Acteur | Rôle |
|---|---|
| L'association (débiteur) | Signe le mandat depuis l'onglet « Mandat de prélèvement » de ses paramètres. Une association dispose d'un seul compte utilisateur, qui fait la demande ; le nom et la fonction du signataire sont déclarés par la personne connectée, sans être rapprochés du compte ni justifiés. |
| CommonLink (créancier) | Identifiant créancier SEPA (ICS) `FR77ZZZ8B4614`, obtenu par Qonto. Nom, adresse, ICS et immatriculation (RCS Antibes) figurent dans la configuration de la plateforme et sur le PDF du mandat. |
| Qonto | Banque de CommonLink, qui présentera les prélèvements. Le mandat est créé chez Qonto et signé sur sa page sécurisée. Schéma **SEPA Core**, le seul que Qonto propose : l'association peut obtenir de sa banque le remboursement d'un prélèvement pendant 8 semaines sans motif, et contester un prélèvement non autorisé pendant 13 mois. |
| Le curateur | Relie une seule fois l'organisation Qonto de CommonLink à la plateforme (« Connecter Qonto », espace curateur, rôle curateur seulement). Juste après l'autorisation, la plateforme lit chez Qonto l'organisation autorisée et refuse toute autre organisation que celle de CommonLink, dont l'identifiant Qonto est fixé dans sa configuration (obligatoire en préproduction et en production ; en local, sans identifiant configuré, ce contrôle n'est pas fait). En cas de refus, rien n'est enregistré : la connexion en place et l'abonnement aux notifications sont conservés, et l'identifiant de l'organisation reçue est montré au curateur. L'identifiant et le nom légal de l'organisation connectée sont affichés dans l'espace curateur. Sans cette connexion, aucune signature n'est possible. |

## 3. La signature, sur la page de Qonto

**Accès.** L'onglet « Mandat de prélèvement » se débloque une fois l'encaissement des dons en place
(prestataire de paiement relié et apte à encaisser). Le serveur applique la même condition : une
demande de signature envoyée sans passer par l'écran est refusée tant que l'encaissement n'est pas
en place.

**Déclaration du signataire.** Avant d'ouvrir la page de Qonto, le signataire saisit :

- son nom et sa fonction (préremplis avec ceux de la dernière signature, modifiables) ;
- le lieu de signature (prérempli avec la ville du siège, modifiable), que la page de Qonto ne
  demande pas ;
- la case « Je suis habilité(e)… », obligatoire.

Les mêmes règles sont appliquées par l'écran et par le serveur : chaque champ est obligatoire, le nom
compte 255 caractères au plus, la fonction et le lieu 100 caractères au plus, et une demande sans la
case cochée est refusée.

**Création chez Qonto.** La plateforme enregistre d'abord la trace de la demande (point 4), puis crée
l'association comme client de CommonLink chez Qonto (une seule fois), puis le mandat. Qonto renvoie
l'adresse de sa page de signature, qui s'ouvre dans un nouvel onglet. Qonto reçoit l'instruction de
**ne pas** envoyer lui-même de courrier électronique de signature. L'IBAN du compte à prélever est
saisi sur la page de Qonto ; la plateforme ne le demande pas. Non encore déployé (17 décembre 2026) : si
la fiche client de l'association a été supprimée chez Qonto, en dehors de la plateforme, celle-ci le
vérifie auprès de Qonto, crée une nouvelle fiche, remplace l'identifiant enregistré et redemande le
mandat une seule fois ; une alerte technique signale l'ancien et le nouvel identifiant. Les mandats déjà
enregistrés gardent l'identifiant de client avec lequel ils ont été créés. Si la suppression n'est pas
confirmée par Qonto, ou si la nouvelle création échoue, la demande est close et l'association peut
recommencer.

**Une demande à la fois.** Une association n'a jamais plus d'un mandat en cours de signature. Pendant
la signature, l'écran propose « Reprendre la signature », qui rouvre la page de Qonto du mandat
en attente, après relecture chez Qonto, sans jamais créer de nouveau mandat ; si Qonto ne propose plus
ce lien (lien expiré, mandat refusé ou annulé), le mandat en attente est clos et l'écran propose une
nouvelle demande, préremplie. Non encore déployé (16 décembre 2026) : il propose aussi « Annuler cette
demande », qui annule chez Qonto le mandat en attente de signature et ramène au formulaire du signataire ;
un mandat de prélèvement signé reste en vigueur, et l'annulation d'un mandat jamais signé n'est pas une
révocation (aucune suspension de la collecte, aucun effet sur les factures). Une nouvelle demande envoyée au serveur sans passer par l'écran est
traitée ainsi : refusée si la précédente est encore en cours de création chez Qonto (moins de
5 minutes) ; si le mandat en attente est relu chez Qonto avec le même compte, le même nom, la même
fonction et le même lieu, son lien est rendu à nouveau ; sinon, il est annulé chez Qonto et remplacé
par un nouveau mandat, avec une nouvelle trace.

**Texte signé.** Le texte du mandat (autorisation normalisée) est celui de la page de Qonto. La
plateforme ne le reproduit pas et ne reçoit pas de Qonto la preuve de la signature elle-même (non
exposée par son interface de programmation) ; elle conserve sa propre trace (point 4) et ce que Qonto
lui renvoie (point 5).

## 4. La trace de la demande de signature

Chaque demande est enregistrée **avant** l'appel à Qonto, de sorte qu'elle existe même si Qonto ne
répond pas :

| Élément conservé | Précision |
|---|---|
| Le compte qui a fait la demande | Identifiant du compte, et son adresse électronique à cette date |
| Le signataire déclaré | Nom, fonction, lieu de signature |
| La case « Je suis habilité(e)… » | Toujours cochée (une demande sans elle est refusée et rien n'est enregistré) |
| La date et l'heure de la demande | |
| L'adresse IP du demandeur | Lue derrière le proxy de l'hébergeur ; à défaut, celle de la connexion |

Ces éléments ne sont **jamais modifiés ni supprimés**. La trace survit au compte : elle ne dépend pas
de son existence. Ce que Qonto renvoie ensuite (identifiant du mandat, référence unique de mandat
dite RUM, date de signature, IBAN, chiffré en base : point 10) et le statut du mandat sont complétés sur la même ligne. Le nom et
la fonction du dernier signataire sont aussi gardés sur le profil de l'association, pour préremplir
la demande suivante.

## 5. Les réponses de Qonto, conservées telles quelles

Chaque réponse de Qonto relative à un mandat (création, relecture, annulation, notification reçue)
est conservée **octet pour octet**, avec son code de réponse et sa date de réception, pour garder le
lien avec la donnée d'origine (récupération, vérification). Elle est enregistrée dans sa propre
transaction : la preuve subsiste même si le traitement qui suit échoue. Ces réponses ne sont jamais
modifiées ni supprimées, et ne sont jamais écrites dans les journaux techniques. Elles contiennent
l'IBAN de l'association et, tant que le mandat attend sa signature, le lien de signature de Qonto :
elles sont donc chiffrées en base (AES-256-GCM, avec la clé qui chiffre déjà les IBAN des bénéficiaires et les données des bénéficiaires effectifs). En production, la plateforme refuse de démarrer sans cette clé ; en préproduction et en local, elle n'a pas de valeur par défaut : le chiffrement n'y est effectif que si elle est définie, sinon ces données sont enregistrées en clair (point 10). Le déchiffrement restitue la réponse octet pour octet.

## 6. La confirmation de la signature : notifications vérifiées, puis relecture

**Notifications de Qonto.** Qonto prévient la plateforme des événements d'un mandat. Chaque
notification porte une signature cryptographique (HMAC-SHA256) calculée avec un secret que la
plateforme a généré à la connexion de Qonto et conserve chiffré. Une notification dont la signature
manque ou est fausse est refusée sans être lue ni conservée.

**La notification ne décide rien.** Elle ne fait que déclencher une **relecture du mandat chez
Qonto** ; seul le résultat de cette relecture change l'état du mandat chez nous. Les états
n'avancent que dans un sens (un mandat signé ne peut que prendre fin), de sorte qu'une notification
reçue deux fois ou une relecture tardive ne change rien.

**Rattrapage.** Une tâche automatique (toutes les heures par défaut) relit chez Qonto les mandats en
attente de signature, ferme les demandes restées plus de 5 minutes sans réponse de Qonto, et relance
l'annulation des mandats remplacés encore actifs chez Qonto. Elle ne décide rien elle-même : tout
passe par la relecture.

**Relecture des mandats signés.** Qonto ne notifie que la signature d'un mandat. Une seconde tâche
automatique relit donc chez Qonto, **une fois par jour par défaut** (délai réglable par la
configuration), chaque mandat signé, pour voir celui que l'association a annulé directement chez Qonto
ou auprès de sa banque (point 8.3). Elle tourne aussi quelques minutes après chaque redémarrage de la
plateforme. Une erreur sur un mandat est journalisée sans interrompre la relecture des autres. Elle
ne tourne pas tant que la connexion de CommonLink à Qonto n'est pas active, ni en mode démonstration.

**Mode démonstration.** En local et en préproduction, un mode démonstration qui simule Qonto peut être
activé (il est désactivé par défaut). Il est interdit en production : la plateforme refuse de démarrer s'il y est activé, et la configuration de
production le fixe à « désactivé ». En mode démonstration, aucune des deux tâches automatiques ne tourne.

## 7. Le PDF du mandat et la copie par courrier électronique

**PDF.** À la signature constatée, la plateforme produit un PDF du mandat, dans la même transaction
qui enregistre la signature, et le conserve ; il n'est jamais regénéré ni supprimé. Ce document est
celui de CommonLink, **pas** le document signé chez Qonto. Il comporte :

- le titre « Mandat de prélèvement SEPA », la RUM, le type de paiement (récurrent), le statut, la date
  et le lieu de signature ;
- le nom, l'adresse et l'ICS du créancier, et son immatriculation en pied de page ;
- le nom et l'adresse de l'association, son IBAN **masqué** (4 premiers et 4 derniers caractères) et
  son identifiant de client chez Qonto ;
- le signataire, sa fonction, la mention « Habilitation à signer… : déclarée », l'adresse
  électronique du compte et la date et l'heure de la demande ;
- la mention « Le mandat a été signé sur la page de Qonto ; ce document n'en reproduit pas le texte ».

L'adresse IP n'y figure pas. L'association télécharge ce PDF depuis l'onglet, pour le mandat en
vigueur, et, tant que la collecte est suspendue après une révocation (point 8.3), pour le dernier
mandat signé.

**Copie par courrier électronique.** Une copie part une fois, après l'enregistrement de la signature,
à l'adresse du compte qui a fait la demande et à l'adresse de contact de l'association si elle est
différente : un texte reprenant les informations du mandat (RUM, compte masqué, date, signataire,
créancier et ICS), avec le PDF en pièce jointe. Un échec d'envoi n'est **pas** renvoyé
automatiquement : il déclenche une alerte technique, et le PDF reste téléchargeable.

## 8. Les verrous et la vie du mandat

### 8.1 Publication d'une campagne

La publication d'une campagne en brouillon exige un mandat **signé et non caduc**, à chaque
publication et pas seulement la première. À défaut, la publication est refusée et le refus est
journalisé (motif `DIRECT_DEBIT_MANDATE_MISSING`, voir `E6-tracage-refus-metriques-rapport-annuel.md`
et `E3-verrou-verification-avant-collecte.md`, point 4.2). La fenêtre de publication signale le
mandat manquant avec un lien vers l'onglet.

Deux chemins ne repassent pas par ce contrôle, comme par les autres conditions de publication : la
remise en ligne d'une campagne mise en pause (possible par l'interface de programmation, sans écran),
et une transition de statut faite depuis l'espace d'administration. Non encore déployé (16 décembre
2026) : l'espace d'administration ne met plus en ligne qu'une campagne en pause : une campagne en brouillon n'est publiée que par son association, avec toutes les conditions de publication ; ces deux chemins ne font donc plus
que remettre en ligne une campagne mise en pause, et le refusent tant que la collecte est suspendue,
par une révocation du mandat (point 8.3) ou pour impayé (point 9 bis de `facturation-commission.md`).
La campagne garde son statut. Ce refus n'est pas journalisé : remettre en ligne une campagne déjà
retenue n'est pas un examen de projet. Un mandat caduc ne bloque pas une remise en ligne, puisque la
caducité n'arrête jamais la collecte d'une campagne en ligne (point 8.2).

### 8.2 Caducité

Un mandat devient caduc après **36 mois sans prélèvement**, comptés depuis le dernier prélèvement
présenté (même rejeté ou remboursé), à défaut depuis la date de signature. La caducité est calculée,
jamais enregistrée : rien n'est envoyé à Qonto. Un mandat caduc **ne bloque jamais une collecte en
cours** ; il bloque la publication suivante, et l'association signe alors un nouveau mandat.

La date du dernier prélèvement présenté est enregistrée par le suivi des prélèvements (point 10, en
production) dès que Qonto indique qu'il a été présenté à la banque (en cours d'encaissement,
encaissé, rejeté, retourné ou remboursé) ; elle ne recule jamais. Un prélèvement refusé ou annulé avant
sa présentation ne compte pas. Un mandat caduc à la date d'un prélèvement n'est pas utilisé : la
facture n'est pas prélevée, avec une alerte (point 10).

### 8.3 Révocation et suspension de la collecte

L'association peut révoquer son mandat depuis l'onglet. En production, après une fenêtre de confirmation qui
indique que la collecte de ses campagnes sera suspendue jusqu'à la signature d'un nouveau mandat, et
que les factures déjà émises restent dues et se règlent par virement. Ce règlement par virement n'est
mis en œuvre que pour une facture envoyée **après** la révocation : son e-mail demande un virement
(point 10). Une facture dont l'e-mail a déjà annoncé un prélèvement n'est pas prélevée sans mandat en
vigueur : la plateforme le constate au moment de créer le prélèvement et une alerte demande un
traitement à la main (point 10, en production) ; l'association ne reçoit toujours ni les
coordonnées du virement ni un nouvel e-mail (non livré). Non encore déployé (14 décembre 2026) : pour une
nouvelle présentation ou un report, l'absence de mandat en vigueur à la date choisie fait passer la facture
« à régler par virement », avec une alerte, sans e-mail ; de même pour un prélèvement rejeté pour un motif de
révocation (MD01, AC06) ; un prélèvement remboursé par la banque alors que le mandat a pris fin fait passer
la facture « à régler par virement », avec une alerte, sans e-mail depuis le 16 décembre 2026 (e-mail 6 B supprimé
par Julian le 15 décembre 2026) ; elle est reprise par le prochain mandat de prélèvement signé (point 10). Le mandat est
annulé chez Qonto (une signature en cours l'est aussi). Qonto refuse l'annulation pendant le traitement d'un
prélèvement : la révocation est alors refusée, avec un message.

**Bouton « Révoquer » et raison de fin (non encore déployé, 15 décembre 2026).** Quand un mandat de prélèvement
signé est en vigueur, le bouton n'est affiché, et la révocation n'est acceptée par la plateforme (même pour une
demande construite à la main, refusée avec un motif), que si aucune campagne de l'association n'est publiée, en
pause ou en attente d'un retour en brouillon, qu'aucune facture n'est restée non réglée et qu'aucun don encaissé
n'attend d'être facturé (les dons trop anciens, jamais facturés automatiquement, ne comptent pas). Sinon le bouton
est remplacé par une ligne grise : « Révocation possible quand aucune campagne n'est publiée ou en pause et qu'aucune
facture n'est due. » **Limite** : une facture réglée ou soldée à la main dans Qonto ne
sort de la liste des factures non réglées que si Qonto la montre payée (relecture horaire des factures envoyées, en
prélèvement, à régler par virement ou en échec de règlement) ; une facture annulée ou compensée par un avoir dans
Qonto, ou bloquée avant son envoi, reste non réglée pour la plateforme, sans écran pour la corriger : le bouton reste
alors remplacé par cette ligne grise, jusqu'à une correction en base. L'annulation d'une demande de
signature en cours, sans mandat signé, reste toujours possible. La fenêtre de confirmation se réduit à la question et à ses deux boutons : il n'y a alors
ni collecte à suspendre ni facture à régler. Chaque fin d'un mandat de prélèvement signé est enregistrée avec sa
raison : révoqué par l'association, annulé en dehors de la plateforme, révoqué par la banque (rejet MD01 ou AC06),
remplacé. La raison voulue est enregistrée avant l'appel à Qonto, pour qu'une relecture du mandat
arrivée entre-temps ne la change pas ; elle est effacée si Qonto refuse l'annulation. Seules les trois premières
sont une révocation : collecte suspendue, encadré de révocation dans l'onglet, publication refusée. Un
remplacement ne suspend rien. Un mandat de prélèvement terminé avant ce changement, sans raison
enregistrée, reste traité comme révoqué pour la suspension, mais ne déclenche aucun effet sur les factures ni
aucun e-mail.

**Effets d'une révocation sur les factures (non encore déployé).** Au passage de facturation qui suit (toutes les
15 minutes), une seule fois par mandat de prélèvement révoqué, et seulement si aucun nouveau mandat de prélèvement
n'est déjà signé : chaque facture non réglée et non contestée dont le prélèvement n'est pas encore créé passe « à
régler par virement » (un e-mail d'avis encore en attente pour elle est abandonné) ; un prélèvement programmé sur ce
mandat de prélèvement est annulé chez Qonto, et l'état de l'échéance relu ensuite décide (annulée ou absente : à
régler par virement) ; un prélèvement déjà parti vers la banque suit son issue ; Qonto injoignable : nouvel essai au
passage suivant. Ensuite, si une campagne est publiée ou en pause, ou s'il reste des factures à régler, l'e-mail 7
des textes de Julian du 10 décembre 2026, mot pour mot, part à l'adresse de contact : objet « collecte suspendue »
quand une campagne est publiée ou en pause, sinon « factures à régler par virement » ; date de la révocation, ou,
après un rejet par la banque, le numéro de la facture rejetée ; paragraphe de suspension de la collecte quand une
campagne est publiée ou en pause ; tableau des factures à régler par virement non contestées (numéro, mois, montant
TTC, numéro à indiquer en référence), avec les coordonnées bancaires de CommonLink ; enfin la phrase qui annonce le
prélèvement des factures dues après la signature d'un nouveau mandat de prélèvement. Son contenu est établi au
moment où il part ; il n'est pas envoyé si plus rien n'est à annoncer, ou si un nouveau mandat de prélèvement a été
signé entre-temps ; sans adresse de contact (alerte) ou sans les coordonnées bancaires de CommonLink, l'envoi
attend le passage suivant. Les factures en « règlement en échec » n'y figurent pas : elles restent traitées à la
main. Une révocation par le bouton, permise seulement quand rien n'est dû et qu'aucune campagne n'est publiée ou en
pause, ne donne lieu à aucun e-mail.

**Révocation par la banque (non encore déployé).** Un prélèvement rejeté pour un motif de révocation (MD01, AC06, ou
absence de mandat sans code) fait passer la facture « à régler par virement » (point 10). Au passage de facturation
suivant, avant toute création de prélèvement, si le mandat de prélèvement débité est toujours celui en vigueur, la
plateforme l'annule chez Qonto (raison : révoqué par la banque), puis en applique les effets décrits ci-dessus ;
l'e-mail 7 cite la facture rejetée. Si Qonto refuse ou ne répond pas, une alerte part (aussi à l'adresse des
finances) et l'annulation est retentée à chaque passage tant que le mandat de prélèvement reste signé. Si un
nouveau mandat de prélèvement l'a déjà remplacé, il n'y a rien à annuler.

**Pas de fin automatique (réponse de Julian du 15 décembre 2026).** Un mandat de prélèvement signé reste en
vigueur après la clôture de la dernière campagne de l'association : il sert de nouveau à la campagne suivante, sans
nouvelle signature, tant qu'il n'est pas caduc (trente-six mois sans prélèvement, point 8.2). Seule l'association y
met fin, par le bouton « Révoquer », permis quand aucune facture ne reste à régler, qu'aucun don encaissé n'attend
d'être facturé et qu'aucune campagne n'est publiée, en pause ou en attente d'un retour en brouillon ; une campagne
en brouillon ne compte pas. L'onglet n'affiche ni le texte prévu « Pour arrêter : clôturez vos campagnes… » ni de
message à la clôture d'une campagne, devenus sans objet.

**Annulation en dehors de la plateforme.** Un mandat signé que l'association annule directement chez
Qonto ou auprès de sa banque est vu par la relecture quotidienne des mandats signés (point 6) : relu
« annulé », il est révoqué chez CommonLink avec la date de cette relecture, avec les mêmes effets
qu'une révocation depuis l'onglet (raison enregistrée : annulé en dehors de la plateforme ; non encore déployé :
mêmes effets sur les factures et même e-mail 7 qu'une révocation par la banque, point ci-dessus). Le délai de détection est d'au plus un intervalle de cette tâche
(un jour par défaut) ; d'ici là, le mandat reste « signé » chez CommonLink. Un mandat signé relu
« expiré » prend fin : la publication est refusée, la collecte n'est pas suspendue. Un mandat signé
relu dans un état qu'il ne peut pas prendre (en attente de signature, refusé, ou un état que Qonto
ne documente pas) reste « signé » et déclenche une alerte technique ; un mandat signé que Qonto ne
connaît plus (réponse 404) reste aussi « signé », avec une alerte technique. Ces alertes se répètent à
chaque relecture tant que la situation dure.

Après une révocation, et tant qu'aucun nouveau mandat n'est signé :

- **les dons sont refusés** avant tout paiement, et le formulaire de don des pages de collecte et du
  formulaire intégrable est désactivé (grisé), avec le message générique d'indisponibilité (il ne
  mentionne pas le mandat) ; la campagne reste en ligne ;
- l'onglet indique la date de révocation et la suspension ;
- la publication d'une campagne est refusée (point 8.1).

La signature d'un nouveau mandat lève la suspension qui suit une révocation, sans autre intervention (pas une
suspension pour impayé, ci-dessous). Non encore déployé (15 décembre
2026) : les factures encore dues sont alors reprises sur lui et annoncées par e-mail (point 8.4) ; l'onglet n'affiche
pas de message après la signature (un bandeau persistant n'y est affiché que pour un problème).

**Suspension pour impayé (non encore déployée, 16 et 17 décembre 2026).** Un curateur peut suspendre la collecte d'une
association dont une facture est « à régler par virement », avec un motif et la date du préavis, envoyé à la main au
moins 15 jours avant ; elle a les mêmes effets que la suspension qui suit une révocation (dons refusés, publication
refusée avec le motif `BILLING_SUSPENDED`, campagnes gardant leur statut), indépendamment du mandat de prélèvement, qui
n'est ni annulé ni modifié. L'association en reçoit un e-mail, et un autre à la levée. Elle est levée à la main par un
curateur, ou automatiquement quand plus rien n'est dû : ni facture « à régler par virement », ni facture reprise sur un
nouveau mandat de prélèvement et pas encore réglée. **La signature d'un nouveau mandat de prélèvement ne la lève donc
pas** (décision de Julian du 17 décembre 2026) : elle déclenche une alerte à l'équipe finances, et le curateur décide de
lever ou non. Après une levée, si le mandat de prélèvement est révoqué, la collecte reste arrêtée.

Tant qu'elle dure, l'onglet affiche en tête, quel que soit l'état du mandat, l'encadré « Collecte de vos campagnes
suspendue depuis le {date}. Elle reprend dès que vos factures dues sont réglées. », dans le style de l'alerte de
révocation, suivi de « Coordonnées du virement dans le détail de chaque facture. » si une facture est à régler par
virement, sinon de « Elles seront prélevées le {date}. » si le prélèvement des factures reprises est annoncé à une seule
date ; rien n'est affiché à la levée. Détail : point 9 bis de la fiche `facturation-commission.md`.

### 8.4 Changement de compte

Un changement de compte se fait par la signature d'un **nouveau mandat**, avec une nouvelle RUM. Le
mandat en vigueur le reste jusqu'à cette signature ; dans la même opération qui enregistre la
nouvelle signature, l'ancien prend fin, puis il est annulé chez Qonto. Si Qonto refuse l'annulation
(prélèvement en cours de traitement), la tâche de rattrapage la relance et une alerte technique est
émise. Chez CommonLink, il n'y a jamais deux mandats signés en vigueur pour une association ; chez Qonto,
l'ancien reste actif tant que son annulation n'a pas abouti. Un e-mail de facture déjà envoyé, qui
annonce le prélèvement sur l'ancien compte, n'est ni corrigé ni renvoyé, et cette facture n'est
prélevée sur aucun des deux comptes : le nouveau mandat, signé le jour de l'e-mail ou après, ne sert
pas pour elle ; une alerte demande un traitement à la main (point 10, en production).

**Reprise des factures dues sur un nouveau mandat de prélèvement (non encore déployé, 15 décembre 2026).** Au
passage de facturation qui suit la signature d'un mandat de prélèvement (premier mandat, changement de compte, ou
après une révocation ou une fin), les factures de l'association encore dues et non contestées sont reprises sur
lui : celles annoncées sur un ancien mandat de prélèvement dont le prélèvement n'est pas encore créé (y compris
après un e-mail 3 qui demandait d'indiquer un autre compte, ou un e-mail de nouvelle présentation ou de report),
celles à régler par virement (mandat de prélèvement révoqué, aucun mandat de prélèvement en vigueur, échec du
report, remboursement sans mandat de prélèvement), celles dont l'e-mail demandait un virement faute de mandat de
prélèvement, et celles en « règlement en échec » faute de mandat de prélèvement ou pour un mandat de prélèvement
remplacé. Chacune repart à la première présentation. Un e-mail à l'adresse de contact les annonce toutes : date de
signature, « La collecte de vos campagnes reprend. » quand la révocation du mandat de prélèvement précédent l'avait
suspendue et qu'une campagne est publiée ou en pause (jamais tant qu'une suspension pour impayé est en vigueur, point 8.3), date du prélèvement, compte masqué, RUM, une ligne par facture
avec son mois et son montant TTC, et l'annonce du rappel cinq jours avant (texte de Julian du 15 décembre 2026, mot
pour mot, non encore déployé ; la RUM suit le compte comme dans les autres e-mails de prélèvement). La date est fixée au moment où l'e-mail part : le
premier 15 au moins dix jours après, jamais avant l'échéance d'une des factures (un renvoi garde la date déjà fixée
tant qu'elle laisse dix jours) ; aucun prélèvement n'est créé avant cet e-mail, et le prélèvement n'est créé que sur
le mandat de prélèvement annoncé (le rappel 5 jours avant suit la même règle). Si un autre mandat de prélèvement est
signé avant la création, la facture est reprise de la même façon par celui-ci. Restent ouverts : une facture qui
attend déjà l'e-mail d'une nouvelle présentation après un échec garde cet e-mail, qui part sur le nouveau mandat de
prélèvement ; une facture contestée entre la reprise et l'e-mail en est retirée, avec une alerte, et s'annonce à la
main ; un prélèvement déjà créé sur l'ancien mandat de prélèvement suit son cours ; les factures en « règlement en
échec » pour une autre raison restent traitées à la main.

## 9. Conservation

**Durée décidée.** Le mandat (trace, réponses de Qonto, PDF) est conservé pendant toute la durée du
contrat, puis 5 ans (décision du 2 décembre 2026). Cette durée couvre le délai de prescription de
5 ans et les 13 mois de contestation d'un prélèvement.

**Ce que fait le code.**

- Aucune fonction de la plateforme ne supprime un mandat, sa trace, une réponse de Qonto ou un PDF :
  ces données ne peuvent qu'être ajoutées et lues. La plateforme ne propose pas non plus de
  suppression de compte.
- La base de données refuse la suppression d'une association tant qu'un mandat lui est rattaché.
- Les éléments de la trace et les réponses de Qonto ne sont jamais modifiés ; seuls le statut du
  mandat et les informations renvoyées par Qonto sont complétés.

**Ce qui n'est pas fait.** La fin de la durée de conservation n'est pas gérée : la fin du contrat
n'est pas enregistrée comme telle, et aucune suppression n'intervient 5 ans après. Les données sont
donc aujourd'hui conservées **sans limite de durée**. La suppression à l'échéance reste à réaliser.

## 10. Ce qui reste ouvert

| Point | État |
|---|---|
| Facturation et prélèvements | Détail de la facturation : fiche `facturation-commission.md` (16 décembre 2026). Calcul mensuel livré (8 décembre 2026 ; lignes de facture le 9 décembre 2026 ; en production) : le 1er de chaque mois, à partir d'1 h du matin (heure de Paris, délai réglable), la plateforme calcule pour chaque association une facture du mois précédent : une ligne pour les dons encaissés du mois (date d'encaissement enregistrée pour le don, heure de Paris) ; une ligne à part pour les dons encore non facturés du mois qui précède le mois facturé (encaissés après l'établissement de sa facture, ou mois resté sans facture) ; sur chaque ligne, 8 % HT arrondis au centime, puis TVA de 20 % arrondie au centime ; les totaux de la facture sont la somme de ses lignes, TVA comprise (méthode de Qonto pour une facture à plusieurs lignes). Aucune facture sans don encaissé à facturer ; une facture peut ne porter qu'une ligne de dons d'un mois antérieur, quand l'association n'a eu aucun don dans le mois facturé. Une seule facture par association et par mois, et un don encaissé compté sur une facture au plus : ces deux règles sont garanties par la base de données, y compris si la plateforme redémarre ou tourne en plusieurs exemplaires ; arrêtée le 1er, elle rattrape le calcul à son redémarrage. Chaque facture garde la liste des dons qu'elle compte, dont la somme est exactement sa base, et ses lignes avec leurs montants. Un don encaissé après l'établissement de la facture de son mois est compté sur une ligne à part de la facture suivante de l'association, qui est rattachée dans la base à la facture de son mois quand elle existe (tant que cette facture n'a pas de numéro chez Qonto, celle qui la cite attend), sans imprimer ce numéro : son libellé est « Dons encaissés en {mois} non facturés jusqu'ici (base : …) » dans tous les cas (réponse J25 de Julian du 10 décembre 2026, appliquée le 11 décembre 2026) ; un don encaissé non facturé daté d'avant le mois qui précède le mois facturé (pour la facture de janvier : avant le 1er décembre) n'est jamais facturé automatiquement : il déclenche une alerte technique et une personne décide. Émission et envoi des factures livrés (9 décembre 2026, en production ; actifs en production, désactivés par réglage en local et en préproduction) : toutes les heures en production (15 minutes ailleurs), juste après le calcul, la plateforme émet chez Qonto chaque facture calculée. Avant tout appel qui crée quelque chose chez Qonto, elle vérifie que les lignes font le total de la facture, que la facture citée par une ligne a déjà son numéro (et n'est pas bloquée), que l'association a une adresse de contact et que sa fiche client chez Qonto est complétée (nom, adresse, SIREN, à défaut RNA) ; sinon la facture attend, une alerte technique part une fois par motif, et un nouvel essai a lieu au passage suivant. La facture est créée chez Qonto, qui la numérote : une ligne par ligne de facture (titre « Commission CommonLink 8 % HT », mois et base dans la description), nature « prestations de services », date d'émission = le jour de l'émission (le 1er en marche normale), échéance = le 15 du même mois si l'émission a lieu au plus tard le 5, sinon le 15 du mois suivant (au moins 10 jours entre la facture et l'échéance), règlement par virement sur le compte Qonto de CommonLink. La plateforme compare le total TTC et la TVA calculés par Qonto aux siens : s'ils diffèrent, la facture est bloquée, ni envoyée ni prélevée, et une alerte demande de l'annuler dans Qonto. Une facture n'est jamais créée deux fois sciemment : son état « en cours d'émission » est enregistré avant l'appel ; si la réponse de Qonto se perd, la facture est recherchée chez Qonto (même client, même mois facturé), au plus tôt 10 minutes après, avant tout nouvel essai ; plusieurs factures trouvées : bloquée, avec alerte. Reste un risque que l'interface de Qonto ne permet pas de voir : une création dont la réponse s'est perdue et que Qonto ne liste pas encore 10 minutes plus tard serait refaite. Le PDF de Qonto est conservé par la plateforme. Envoi : si le client est joignable par le réseau de la facture électronique (relu chez Qonto à chaque envoi), la facture est confiée à Qonto pour ce réseau, puis l'e-mail de CommonLink part sans PDF ; sinon, ou si Qonto refuse (alerte), l'e-mail de CommonLink part avec le PDF. Cet e-mail, adressé à l'adresse de contact de l'association, vaut notification préalable : numéro, mois, montant TTC et, si l'association a un mandat de prélèvement signé au moment de l'envoi, date du prélèvement, compte débité masqué, référence du mandat de prélèvement (RUM) et identifiant créancier SEPA (ICS) ; sans mandat signé, il demande un virement sur le compte de CommonLink (IBAN et BIC de CommonLink, numéro de facture en référence) au plus tard à une date. Cette date annoncée (prélèvement ou date limite du virement) est l'échéance de la facture quand l'e-mail part au moins 10 jours avant elle (jour de Paris). Or l'e-mail peut partir après la date d'émission : PDF pas encore produit par Qonto, Qonto injoignable, adresse de contact manquante, envoi en échec. S'il part moins de 10 jours avant l'échéance, ou après elle, la date annoncée est reportée au 15 suivant qui laisse au moins 10 jours (e-mail parti le 6 janvier pour une échéance au 15 janvier : 15 février ; parti le 20 janvier : 15 février) ; elle n'est donc jamais passée. La facture Qonto garde l'échéance imprimée ; l'e-mail le dit en une phrase et précise qu'aucune pénalité ne s'applique ; une alerte technique signale chaque report. Un e-mail en échec est renvoyé au passage suivant, avec une date calculée au jour du nouvel envoi (un doublon reste possible si la plateforme s'arrête entre l'envoi et son enregistrement). La date d'envoi, ce qui a été annoncé (prélèvement ou virement) et la date annoncée sont enregistrés ; le prélèvement a lieu à cette date. Une facture émise qui attend encore son PDF ou une réponse de Qonto plus de 24 heures après son émission déclenche une alerte technique, une seule fois tant que ce motif ne change pas ; les essais continuent à chaque passage. L'envoi par le réseau de la facture électronique n'existe pas dans l'environnement de test de Qonto : **il n'a jamais été éprouvé** ; la plateforme sait seulement que Qonto l'a accepté, pas que l'association l'a reçu, et un refus du réseau n'est pas suivi. Textes de l'e-mail : ceux de Julian du 10 décembre 2026 (e-mail 1), appliqués le 11 décembre 2026 : objet avec la date du prélèvement en toutes lettres, montant TTC suivi de « 8 % HT des dons encaissés en {mois facturé}, soit {base}, plus la TVA », date du prélèvement, compte masqué, « RUM …, créancier CommonLink, ICS … », annonce du rappel, signature « L'équipe CommonLink » ; la version « virement » et la phrase de report, absentes de ses textes, restent à valider par lui. Mentions de retard imprimées par Qonto sur la facture (pénalités, indemnité forfaitaire, escompte) : elles viennent des réglages de facturation de l'organisation Qonto, que la plateforme n'envoie pas ; tant que ces réglages ne reprennent pas le texte de Julian du 10 décembre 2026 (article 23 : taux de la Banque centrale européenne majoré de dix points, 40 €, escompte néant), Qonto imprime son texte par défaut (« trois fois le taux d'intérêt légal »), contraire à l'article 23. Prélèvements livrés (10 décembre 2026, en production ; actifs en production, désactivés par réglage en local et en préproduction) : toutes les heures en production (15 minutes ailleurs), après l'émission, la plateforme crée chez Qonto le prélèvement de chaque facture envoyée dont l'e-mail annonçait un prélèvement : un par facture, au montant TTC de la facture, à la date annoncée, avec le numéro de facture en référence. Qonto exige de le créer au plus tard 3 jours ouvrés avant cette date (jours ouvrés du système de paiement européen TARGET2) : la création a lieu le 4e ou le 3e jour ouvré avant (pour le 15 janvier 2027 : les 11 et 12 janvier). Avant de le créer, la plateforme relit chez Qonto le mandat (signé, avec sa référence, non caduc à la date du prélèvement) et la facture ; une facture déjà payée chez Qonto passe « réglée » sans prélèvement. La facture n'est pas prélevée, et une alerte demande un traitement à la main, si la dernière date de création est passée, si aucun mandat signé n'est en vigueur, si le mandat en vigueur a été signé le jour de l'envoi de l'e-mail ou après (l'e-mail annonçait le prélèvement sur un autre mandat, point 8.4), si la facture est annulée chez Qonto ou si Qonto refuse la création ; si Qonto est injoignable, un nouvel essai a lieu au passage suivant, avec une alerte le dernier jour. Une facture n'est jamais prélevée deux fois sciemment : la base n'admet qu'un prélèvement par facture et par date, et la demande est enregistrée avant l'appel à Qonto ; si la réponse se perd, le prélèvement est recherché chez Qonto (même référence, même mandat, même date) au plus tôt 10 minutes après, avant tout nouvel essai ; s'il en trouve plusieurs, la plateforme garde le plus ancien et annule aussitôt les autres, avec une alerte. Si le montant enregistré par Qonto diffère du montant TTC de la facture, le prélèvement est annulé aussitôt, avec une alerte. Qonto n'informe pas l'association du prélèvement : CommonLink lui envoie un e-mail de rappel 5 jours avant la date (au plus tard la veille si un passage a été manqué), un par association et par date, à l'adresse de contact (texte de Julian du 10 décembre 2026, e-mail 2) : date, total, compte débité masqué, RUM, chaque facture avec son montant, sans ICS ni lien ; sans adresse de contact, une alerte part et aucun rappel n'est envoyé ; l'e-mail de facture annonce ce rappel. Suivi : le résultat de chaque prélèvement est relu chez Qonto toutes les heures (aucune notification de Qonto n'est utilisée) ; encaissé, la facture passe « réglée » et elle est marquée payée chez Qonto ; un prélèvement encaissé reste relu une fois par jour pendant 70 jours (une contestation est possible pendant 8 semaines). En production : rejeté, refusé ou annulé, la facture passe « règlement en échec » ; retourné ou remboursé, aussi ; chaque échec déclenche une alerte qui cite le motif donné par la banque, et après le remboursement d'une facture déjà marquée payée chez Qonto, l'alerte demande de la repasser à la main « non payée » chez Qonto. Échecs, non encore déployé (14 décembre 2026, tableau des motifs de Julian du 10 décembre 2026) : le code de motif ISO donné par la banque est lu d'abord, le groupe de motif de Qonto à défaut ; un prélèvement retourné est traité comme rejeté. Rejeté pour un motif de révocation (MD01, AC06, ou groupe « absence de mandat » sans code) : la facture passe « à régler par virement », n'est jamais présentée de nouveau, avec une alerte ; non encore déployé (15 décembre 2026), le mandat de prélèvement est ensuite annulé chez Qonto et l'association reçoit l'e-mail 7 (point 8.3). Rejeté pour une cause de notre côté (configuration, éligibilité, prélèvement non activé, plafond atteint), refusé ou annulé par Qonto : présentée de nouveau le premier 15 au moins dix jours après son e-mail, avec une alerte, sans compter parmi les trois présentations et jamais « à régler par virement » (non encore déployé, 16 décembre 2026, règle de Julian du 15 décembre 2026) ; de même pour un prélèvement pas créé chez Qonto avant la dernière date de création, une création refusée par Qonto et un prélèvement créé avec un autre montant (annulé chez Qonto). Cette nouvelle présentation est annoncée par un e-mail qui n'en impute pas la cause à l'association (« pour une raison qui ne dépend pas de vous », « Vous n'avez rien à faire »), avec la date, le montant, le compte masqué et la RUM ; une erreur durable de notre côté représente donc la facture chaque mois, le 15, avec une alerte à chaque fois. Remboursé pour un prélèvement non autorisé (MD01) : « règlement en échec », traitée à la main, avec une alerte, affichée « à régler par virement » à l'association (règle de Julian du 15 décembre 2026). Tout autre rejet (provision insuffisante, compte clos…) ou remboursement : présentation suivante ; un remboursement alors que le mandat de prélèvement a pris fin fait passer la facture « à régler par virement » (sans e-mail depuis le 16 décembre 2026, e-mail 6 B supprimé par Julian). Trois présentations au plus : la nouvelle présentation (2e) a lieu le premier jour ouvré TARGET2 au moins 10 jours après son e-mail, le report (3e) le premier 15 au moins 10 jours après le sien ; l'échec du report fait passer la facture « à régler par virement », avec une alerte « article 31 » (préavis à la main). Chaque présentation suivante est annoncée par un e-mail à l'adresse de contact, textes de Julian du 10 décembre 2026 mot pour mot : e-mail 3 après un rejet (avec la demande d'un autre compte pour les motifs AC01, AC04 et AG01), e-mail 4 après un remboursement, e-mail 5 pour le report (avec la date limite d'un virement anticipé, la facture du mois suivant prélevée le même jour s'il y en a une, et le lien vers l'espace de l'association ; première phrase réécrite par Julian le 15 décembre 2026, non encore déployée) ; chacun donne la date, le montant, le compte masqué et la RUM, et les e-mails 3 et 4 l'adresse finances@common-link.org pour contester le montant. La date est enregistrée avant l'envoi ; un renvoi garde la même date tant qu'elle laisse 10 jours ; ensuite le rappel 5 jours avant et la création du prélèvement suivent le circuit de la première présentation (le jour du rappel est toujours postérieur à l'e-mail, vérifié jour par jour sur deux ans). Avant chaque e-mail, la facture et le mandat de prélèvement sont relus chez Qonto : facture payée entre-temps, elle passe « réglée » sans e-mail ; facture annulée chez Qonto, « règlement en échec », alerte ; aucun mandat de prélèvement en vigueur à la date choisie, « à régler par virement », alerte, sans e-mail ; un mandat signé le jour même attend le lendemain. Une facture « à régler par virement » après l'échec du report reçoit l'e-mail 6 (coordonnées bancaires de CommonLink, numéro de facture en référence) ; après un remboursement sans mandat de prélèvement, aucun e-mail (e-mail 6 B supprimé). Sans adresse de contact, une alerte part et l'e-mail attend. Une facture marquée payée chez Qonto par la plateforme puis remboursée ou rejetée est repassée « non payée » chez Qonto par la plateforme ; un refus de Qonto déclenche une alerte, avec un nouvel essai à chaque passage. Virement, non encore déployé : chaque facture encore due, que la plateforme n'a pas elle-même marquée payée chez Qonto, y est relue au plus une fois par heure ; payée (virement rapproché par Qonto ou marquage à la main), elle passe « réglée » ; un prélèvement encore programmé est annulé chez Qonto et n'est plus suivi si son échéance est relue annulée ; si le prélèvement est déjà parti vers la banque, une alerte demande de vérifier puis de rembourser le virement à la main une fois le prélèvement arrivé. Contestation, non encore déployée : un curateur peut contester une facture envoyée et non réglée depuis la fiche de l'association (boutons à l'écran livrés le 16 décembre 2026), avec la date du message de l'association puis, à la reprise, la réponse donnée, chaque contestation étant conservée (17 décembre 2026, point 9 de `facturation-commission.md`) ; tant qu'elle est contestée, aucun prélèvement n'est créé, aucun rappel ni e-mail d'avis n'est envoyé, et un prélèvement programmé est annulé chez Qonto ; un prélèvement déjà parti vers la banque suit son cours (alerte) ; la levée de la contestation le jour du rappel du prélèvement annoncé ou après fait présenter la facture de nouveau, comme pour une cause qui ne dépend pas de l'association (non comptée, jamais « à régler par virement »), avec une alerte (16 décembre 2026). Les alertes des factures non prélevées et des échecs partent aussi à l'adresse des finances quand elle est configurée. La date du dernier prélèvement présenté est enregistrée sur le mandat (point 8.2). Aucun débit bancaire réel, aucun rejet ni remboursement réel n'a été observé : l'environnement de test de Qonto ne présente aucun prélèvement à une banque (point 11). En production jusqu'au déploiement de la partie 2 : aucune nouvelle présentation, aucun report, aucun e-mail après un échec, aucun suivi d'un virement (une facture réglée par virement reste « envoyée » dans la plateforme). Suspension pour impayé, non encore déployée : point 8.3. Non livrés : une facture non prélevée au moment de créer son prélèvement, à n'importe quelle présentation (mandat absent, remplacé ou caduc, facture annulée chez Qonto ; la dernière date de création passée est présentée de nouveau depuis le 16 décembre 2026, non encore déployé), reste traitée à la main à partir de l'alerte, sans e-mail ; non encore déployé (15 décembre 2026), celles qui ne l'ont pas été faute de mandat de prélèvement ou pour un mandat de prélèvement remplacé sont reprises et annoncées sur le prochain mandat de prélèvement signé, y compris après un e-mail 3 qui demandait d'indiquer un autre compte (point 8.4) ; les autres restent à la main ; le sens réel des motifs de rejet n'a jamais été observé ; aucun suivi des refus sur le réseau de la facture électronique ; un e-mail déjà envoyé n'est jamais corrigé : si l'association change de compte ensuite, l'annonce nomme l'ancien compte ; en production la facture n'est pas prélevée ; non encore déployé, elle est annoncée de nouveau et prélevée sur le nouveau compte (voir « Changement de compte » ci-dessous) ; si elle révoque son mandat de prélèvement après un e-mail qui annonçait un prélèvement, en production la facture n'est pas prélevée (alerte) et ne reçoit ni coordonnées de virement ni nouvel e-mail, alors que la fenêtre de révocation annonce un règlement par virement ; non encore déployé, le bouton « Révoquer » n'est plus proposé tant qu'une facture reste à régler, et une révocation venue d'ailleurs fait passer la facture au virement avec l'e-mail 7 (point 8.3) ; une facture bloquée n'est ni réémise ni remplacée par la plateforme (l'association n'est pas facturée pour ce mois tant qu'une personne n'intervient pas, et une facture dont une ligne la cite attend sans limite) ; écran Facturation, non encore déployé (lecture côté serveur le 15 décembre 2026, écran le 16 décembre 2026) : factures envoyées seulement, de l'association connectée seulement, statut affiché calculé par une seule règle, détail des lignes et des dons, PDF conservé, estimation du mois en cours avec la date de la prochaine facture et du prochain prélèvement, état du mandat de prélèvement (compte masqué, référence, révocation) ; coordonnées bancaires de CommonLink, tirées de la configuration, seulement pour une facture à régler par virement, et pour une facture reportée par l'e-mail 5 jusqu'à la date limite du virement anticipé que cet e-mail annonce (« Régler plus tôt par virement », 16 décembre 2026 ; un virement arrivé après cette date est remboursé à la main, le prélèvement étant déjà créé) ; pas encore d'historique du règlement de chaque facture (débrief d'après sprint) ; l'e-mail de facture porte depuis le 15 décembre 2026 le lien « Vous la retrouvez aussi dans votre espace, rubrique Facturation », qui ne doit pas partir en production avant l'écran ; le rappel ne contient aucun lien (11 décembre 2026). |
| Conditions générales du 10 décembre 2026 | Les conditions applicables aux associations (articles 22, 23, 31 et 34) décrivent des étapes livrées : le prélèvement le 15 annoncé par l'e-mail de facture, au moins dix jours avant, et un rappel 5 jours avant ; la suspension immédiate de la collecte après une révocation et la caducité au bout de trente-six mois (points 8.2 et 8.3). Elles décrivent aussi des étapes livrées le 14 décembre 2026 mais **non encore déployées**, faites à la main dans Qonto jusqu'au déploiement : la nouvelle présentation d'un prélèvement rejeté ou remboursé, annoncée dix jours avant ; l'absence de nouvelle présentation tant qu'une contestation du montant n'a pas reçu de réponse (contestation posée par un curateur, traitée comme une réclamation et conservée depuis le 17 décembre 2026) ; le report au 15 suivant après un second échec. Puis des étapes livrées le 15 décembre 2026 mais **non encore déployées** : le prélèvement des factures dues sur un nouveau mandat de prélèvement, au plus tôt dix jours après l'e-mail qui l'annonce (texte de Julian du 15 décembre 2026). Et une étape **non livrée** : la fin du mandat de prélèvement à la fin du contrat. Cinq écarts entre ces conditions et la plateforme restent ouverts : (1) l'article 22 dit que « la facture indique le montant et la date du prélèvement » ; la facture de Qonto est émise avec un règlement par virement sur le compte de CommonLink et ne porte pas la date du prélèvement, que seul l'e-mail de facture annonce ; (2) l'article 22 dit qu'« aucune facture n'est émise pour un mois sans don » ; une facture qui ne porte que des dons d'un mois antérieur encore non facturés est émise même quand le mois facturé n'a eu aucun don ; (3) l'article 22 dit que la commission « est prélevée le 15 de ce mois » ; quand l'e-mail de facture part moins de dix jours avant ce 15, ou après lui, le prélèvement est reporté au 15 suivant qui laisse dix jours ; (4) la politique de confidentialité indique que Qonto reçoit « le cas échéant » le numéro SIREN de l'association ; sans SIREN, Qonto reçoit son numéro RNA (point 6 de la note `docs/cgu-impacts-sprint-mandat-prelevement.md`) ; (5) la fin du mandat de prélèvement par CommonLink une fois les factures réglées, après la clôture de la dernière campagne, n'est pas retenue (réponse de Julian du 15 décembre 2026) : le mandat de prélèvement reste en vigueur jusqu'à sa révocation par l'association, à reprendre dans les conditions. Julian a répondu à ces cinq points le 17 décembre 2026 par des textes, repris le même jour dans le fichier de textes du site vitrine (articles 22, 23 et 31, politique de confidentialité) et non encore en ligne : jusqu'à la mise en production de cette nouvelle version, les cinq écarts demeurent. |
| Suspension pour impayé, clôture et suspension d'une campagne ou d'une association | La suspension pour impayé est livrée, non déployée (16 et 17 décembre 2026 ; point 8.3, règle et limites au point 9 bis de `facturation-commission.md`). La clôture et la suspension d'une campagne ou d'une association ne sont pas livrées. L'association ne peut ni clôturer ni mettre en pause une campagne à l'écran, et le curateur n'a ni liste des campagnes ni écran pour changer leur statut (seule l'interface de programmation le permet) : sujet renvoyé à un sprint séparé, à définir avec Julian (décision du 15 décembre 2026). Aucune règle de la facturation n'en dépend. |
| Changement de compte entre l'annonce du prélèvement et le prélèvement | Traité par l'absence de prélèvement (10 décembre 2026, en production). L'e-mail de facture annonce le prélèvement sur le compte (masqué) du mandat signé au moment de l'envoi. Si l'association signe ensuite un nouveau mandat, l'annonce déjà envoyée n'est ni corrigée ni renvoyée, et la facture n'est prélevée sur aucun des deux comptes : l'ancien mandat a pris fin, le nouveau, signé le jour de l'e-mail ou après, ne sert pas pour elle ; une alerte demande un traitement à la main. Non encore déployé (15 décembre 2026) : la facture est annoncée de nouveau par l'e-mail envoyé après la signature, et prélevée sur le nouveau compte au premier 15 au moins dix jours après cet e-mail ; de même après un e-mail 3 qui demandait d'indiquer un autre compte (motifs AC01, AC04, AG01), ou après l'e-mail d'une nouvelle présentation ou d'un report (point 8.4). Reste ouvert : un prélèvement déjà créé sur l'ancien mandat de prélèvement suit son cours ; une facture contestée entre la signature et l'e-mail s'annonce à la main. |
| Chiffrement en base | Fait (audit de fin de sprint du 6 décembre 2026) : l'IBAN du mandat et les réponses de Qonto, qui contiennent l'IBAN et le lien de signature, sont chiffrés en base (AES-256-GCM, avec la clé qui chiffre déjà les IBAN des bénéficiaires et les données des bénéficiaires effectifs). En production, la plateforme refuse de démarrer sans cette clé ; en préproduction et en local, elle n'a pas de valeur par défaut : le chiffrement n'y est effectif que si elle est définie, sinon ces données sont enregistrées en clair. Ils ne sont affichés que masqués et ne sont jamais écrits dans les journaux. Une base ne peut donc pas être recherchée par IBAN. Reste ouvert : les lignes écrites en clair avant ce changement ne sont pas reprises ; une fois la clé définie, elles ne peuvent plus être relues et doivent être supprimées manuellement (aucun mandat n'existe en production). |
| Notifications de Qonto | La signature est vérifiée, mais sans fenêtre de temps : une notification authentique rejouée serait acceptée (elle ne déclenche qu'une relecture chez Qonto, sans effet propre). Une liste d'adresses IP d'origine figure dans la configuration sans être appliquée. |
| Mandat signé annulé en dehors de la plateforme | Fait (audit de fin de sprint du 6 décembre 2026) : chaque mandat signé est relu chez Qonto une fois par jour par défaut (délai réglable) ; relu « annulé », il est révoqué : collecte suspendue, publication refusée (points 6 et 8.3). Reste ouvert : le délai de détection, d'au plus un intervalle de cette tâche, pendant lequel le mandat reste « signé » chez CommonLink ; un mandat signé relu dans un état qu'il ne peut pas prendre, ou inconnu de Qonto (404), reste « signé » avec une alerte technique, jusqu'à l'intervention d'une personne. Rien n'est relu en mode démonstration. Cette relecture n'a pas encore été exercée dans l'environnement de test de Qonto (point 11). |
| Suppression à l'échéance de conservation | Non réalisée (point 9). |
| Publication par une remise en ligne après pause ou par l'administration | Non encore déployé (16 décembre 2026) : refusée tant que la collecte est suspendue, par une révocation ou pour impayé (point 8.1). L'administration ne met plus en ligne une campagne en brouillon. Reste ouvert : un mandat caduc ne bloque pas une remise en ligne après pause, le refus n'est pas journalisé, et les autres conditions de publication n'y repassent pas. |

## 11. Éléments de preuve

Les classes de test du mandat couvrent notamment : la trace et ses règles de saisie, le refus sans
la case cochée, la demande unique en cours, la création chez Qonto (réponses capturées en sandbox),
la reprise de la signature et l'expiration du lien, la vérification de la signature des
notifications, la relecture et ses états, la tâche de rattrapage et la relecture quotidienne des
mandats signés (un mandat annulé chez Qonto devient révoqué, collecte suspendue), le PDF (mentions, IBAN masqué),
la copie par courrier électronique, la caducité, le remplacement, la révocation et la suspension de
la collecte, le refus de publication et sa journalisation, le chiffrement en base de l'IBAN et des
réponses de Qonto. Le parcours complet (notification,
relecture, PDF, remplacement, révocation, reprise) est exécuté sur une vraie base PostgreSQL.

Émission et envoi des factures (complément du 9 décembre 2026, en production) : recette dans l'environnement de
test de Qonto le 9 décembre 2026, avec le vrai client de la plateforme : mise à jour de la fiche client, facture à deux
lignes de base 1,00 € acceptée avec une TVA de 0,04 € et un TTC de 0,20 € (TVA arrondie sur chaque ligne, comme le
calcule la plateforme), PDF imprimant les deux lignes, l'échéance et « Type de transaction : Services », facture
retrouvée par la recherche qui suit une réponse perdue, puis annulée ; l'envoi par le réseau de la facture électronique
y est refusé (403) : il n'existe pas dans cet environnement et n'a jamais été éprouvé. Le parcours en mode
démonstration (facture citée émise d'abord, réponse de Qonto perdue puis facture retrouvée sans doublon, PDF conservé,
e-mail) est exécuté sur une vraie base PostgreSQL. Exécution du 9 décembre 2026 : les douze classes de test touchées
(178 tests) et la suite complète hors conteneurs (2 681 tests, dont 4 ignorés), sans échec.

Prélèvements (complément du 10 décembre 2026, en production) : le parcours en mode démonstration
(prélèvement créé une seule fois dans sa fenêtre, en cours d'encaissement puis encaissé, facture réglée et
marquée payée chez Qonto, date du dernier prélèvement présenté du mandat enregistrée et jamais reculée ; réponse
de Qonto perdue puis prélèvement retrouvé sans doublon ; rejet pour provision insuffisante, motif conservé, rien
de présenté de nouveau) et les contraintes de la base (un prélèvement par facture et par date, un rappel par
association et par date) sont exécutés sur une vraie base PostgreSQL. Exécution du 10 décembre 2026 : les
22 classes de test sur vraie base PostgreSQL (139 tests) et la suite complète hors conteneurs (2 730 tests,
dont 4 ignorés), sans échec. Recette dans l'environnement de test de Qonto le 10 décembre 2026, avec le vrai
client de la plateforme et un mandat de prélèvement signé : prélèvement de 0,20 € créé (montant, référence, mandat
et date relus tels qu'envoyés), retrouvé par la recherche qui suit une réponse perdue (et pas à une autre date), sa
collection relue « en attente », une facture de test marquée payée puis relue « payée », le prélèvement annulé et
sa collection relue « annulée ». Cet environnement ne présente aucun prélèvement à une banque : l'encaissement, le
rejet et le remboursement n'y ont pas été observés.

Échecs, nouvelle présentation, report, virement et contestation (complément du 14 décembre 2026, non encore
déployé) : le classement de chaque ligne du tableau des motifs, les textes des e-mails 3 à 6 mot pour mot et leur
vocabulaire, les dates (nouvelle présentation, report, date limite du virement, jour du rappel postérieur à l'e-mail
vérifié pour chaque jour de 2027 et 2028), la relecture d'un virement et l'annulation d'un prélèvement programmé, la
contestation (rôles, refus, levée trop tardive) sont couverts par des tests. Le parcours complet en mode démonstration
(rejet, e-mail 3, nouvelle présentation créée dans sa fenêtre, rejet, e-mail 5, report au 15, rejet, alerte article 31,
e-mail 6, virement relu « payé », facture réglée) est exécuté sur une vraie base PostgreSQL, avec la migration V120.
Exécution du 14 décembre 2026 : les quatre classes de facturation sur vraie base PostgreSQL (46 tests) et la suite
complète hors conteneurs (2 783 tests, dont 4 ignorés), sans échec. Recette à faire dans l'environnement de test de
Qonto : repasser une facture « non payée » (unmark_as_paid) ; l'annulation d'un prélèvement programmé y a été
éprouvée le 10 décembre 2026.

Fin du mandat de prélèvement et nouveau mandat de prélèvement (complément du 15 décembre 2026, non encore déployé,
migrations V121 et V122) : la raison de fin selon chaque chemin (bouton, annulation en dehors de la plateforme, rejet
par la banque, remplacement, relecture arrivée avant celle de notre annulation), le refus de la valeur « fin
automatique » par la base (V122), la suspension selon la
raison, le refus du bouton « Révoquer » et ses deux motifs, les effets d'une révocation sur chaque état de facture,
l'annulation par la banque et ses nouveaux essais, les trois variantes de l'e-mail 7 mot pour mot, la reprise
des factures dues, l'e-mail de signature et sa date, la création du
prélèvement sur le seul mandat de prélèvement annoncé et l'affichage de l'onglet sont couverts par des tests. Sont
exécutés sur une vraie base PostgreSQL : le parcours rejet MD01, mandat de prélèvement annulé chez Qonto, factures à
régler par virement, e-mail 7, nouveau mandat de prélèvement, factures reprises et annoncées, prélèvement sur le
nouveau mandat de prélèvement, factures réglées, campagne clôturée par l'interface de programmation, mandat de
prélèvement maintenu en vigueur ; et le changement de compte après un e-mail 3 (facture annoncée de nouveau et prélevée
sur le nouveau compte). Exécution du 15 décembre 2026 : la suite complète hors conteneurs (2 843 tests, dont
4 ignorés) et les 68 classes de test sur conteneur (580 tests, dont 2 ignorés), sans échec ; après le retrait de
la fin automatique, la suite complète hors conteneurs (2 836 tests, dont 4 ignorés) et les trois classes sur conteneur concernées
(54 tests), sans échec. Recette à faire dans
l'environnement de test de Qonto : annulation d'un mandat de prélèvement par la plateforme avec sa raison, e-mail 7,
reprise des factures dues sur un nouveau mandat de prélèvement.

Exécution du 6 décembre 2026 : les cinq classes de test touchées en dernier (98 tests) et la suite
complète hors conteneurs (2 473 tests), sans échec.

Le parcours réel a été vérifié dans l'environnement de test de Qonto le 4 décembre 2026 : création du
client et du mandat, signature sur la page de Qonto, relecture « signé » ; annulation par l'interface
de programmation et depuis l'application Qonto, relue « annulé » par une relecture déclenchée à la
demande lors de la recette. La relecture quotidienne des mandats signés (ajoutée le 7 décembre 2026)
n'a été exécutée qu'avec le Qonto simulé du mode démonstration, sur une vraie base PostgreSQL.

---

*Document établi le 6 décembre 2026, à la fin du sous-sprint « mandat de prélèvement SEPA »
(signature chez Qonto, trace, réponses conservées, notifications vérifiées, PDF et copie,
verrous de publication et de collecte, caducité, remplacement, révocation).*
