# Synthèse fonctionnelle — Sprint 19 LCB-FT

**Document de synthèse à destination de la commission juridique**

| | |
|---|---|
| **Entité** | CommonLink |
| **Nature du document** | Synthèse fonctionnelle non technique — vue d'ensemble du Sprint 19 |
| **Périmètre** | Épiques LCB-FT E1 à E6 — état au 21 août 2026 |
| **Rédacteur** | Équipe technique CommonLink |
| **Date** | 11 août 2026 — mises à jour des 14, 17 et 21 août 2026 |
| **Suivi des livrables** | https://app.asana.com/1/1213718564226627/project/1213723193546726 *(liens par livrable en section 6)* |

---

## 1. Avertissement de portée

Ce document est une **vue de synthèse** du Sprint 19 du dispositif LCB-FT de CommonLink. Il ne se substitue pas aux seize fiches de contrôle détaillées produites individuellement pour chaque livrable (voir liste en section 6). Les fiches individuelles font autorité pour la description précise de chaque contrôle et de ses éléments de preuve.

Le dispositif LCB-FT de CommonLink est organisé en **six responsabilités** conformément aux obligations de transposition des 4e et 5e directives LCB-FT. Ce sprint a permis de progresser principalement sur les responsabilités 3 et 4. Les responsabilités 1, 2, 5 et 6 restent partiellement ou totalement à réaliser — elles sont identifiées comme telles dans chaque section.

**Aucune conclusion sur la conformité globale du dispositif ne peut être tirée de ce document.**

La plateforme n'est pas encore déployée en production. La grande majorité des contrôles décrits est vérifiée par des contrôles automatisés. L'ensemble ne sera opposable à des tiers qu'à compter de la mise en production.

**Portée exacte de la couverture des mécanismes de niveau base de données — précisée le 21 août 2026.** Les mises à jour antérieures indiquaient que ces mécanismes n'étaient validés qu'à la main, l'environnement de test reconstruisant le schéma sans exécuter les migrations. Ce n'est plus exact : depuis le 19 août 2026, un contrôle automatisé démarre l'application contre une base PostgreSQL vide, y exécute la totalité des migrations dans l'ordre, et n'aboutit que si le schéma produit correspond exactement au mapping des entités. Il en découle une distinction que la commission doit tenir :

- **est désormais établi** que les migrations concernées *s'appliquent* sans erreur sur une base vierge — révocation des droits de modification et déclencheur d'immuabilité du journal (V51), catégories de personnes physiques et extension des sujets journalisables (V63), table de preuve et extension des catégories d'alerte (V64) ;
- **n'est pas établi** qu'une tentative de modification ou de suppression du journal soit *effectivement refusée*. Les deux contrôles qui exécuteraient une telle tentative sont écrits mais désactivés. Appliquer un script et constater l'effet du garde-fou qu'il installe sont deux choses distinctes ; seule la première est couverte.

Deux réserves s'y ajoutent, et la première a une portée plus large que ce seul contrôle. Depuis le 19 août 2026, la réussite des tests conditionne le déploiement de la plateforme — ce qui n'était pas le cas auparavant. Mais cette porte s'exécute sur un environnement dépourvu de moteur de conteneurs et **écarte l'intégralité des contrôles qui en requièrent un**, c'est-à-dire tous ceux qui s'exécutent contre une base de données réelle. Le contrôle des migrations décrit ci-dessus en fait partie, mais il n'est pas seul : une part des contrôles présentés comme automatisés dans les fiches de ce dispositif n'est vérifiée que par la suite complète lancée localement, et non avant chaque déploiement. Les contrôles ne touchant pas la base de données sont, eux, exécutés par la porte de déploiement. Seconde réserve : le motif d'environnement invoqué pour désactiver les deux contrôles de refus — moteur de conteneurs injoignable — n'est plus exact, ce qui rend leur réactivation à reprendre ; son résultat n'est pas anticipé ici.

**Un rapport d'audit de sécurité distinct est désormais disponible.** Un audit de sécurité de la plateforme a été conduit le 20 août 2026 et consigné dans `docs/security/audit-2026-08-20.md`. Il ne relève pas du dispositif LCB-FT et n'est pas repris ici, à deux exceptions près, portées dans le présent document parce qu'elles touchent directement des affirmations du dispositif : la faille de cloisonnement du rôle de responsable de la conformité (section 3, épique E1) et l'état de la revue de sécurité attendue au titre de la responsabilité n° 6 (section 7.2).

---

## 2. Résumé fonctionnel du sprint

Le Sprint 19 a livré l'essentiel de l'infrastructure de lutte contre le blanchiment de capitaux et le financement du terrorisme (LCB-FT) pour la plateforme CommonLink. En termes fonctionnels, il a permis de :

1. **Créer un rôle de responsable de la conformité** séparé de tous les autres rôles, avec des accès strictement cloisonnés et non cumulables.
2. **Poser l'infrastructure de la classification des risques** : chaque association reçoit un niveau de risque (bas, standard, élevé) qui détermine l'intensité des vérifications requises. Le document de classification reste à valider par l'organe compétent.
3. **Vérifier l'identité et le périmètre des associations** avant toute ouverture de collecte : existence légale dans les registres publics, conformité avec la loi de 1901, identification des bénéficiaires effectifs.
4. **Bloquer automatiquement toute entrée en relation** avec une association, un représentant légal ou un bénéficiaire effectif faisant l'objet d'une mesure de gel des avoirs — sans possibilité de contournement par un opérateur.
5. **Bloquer automatiquement tout don** provenant d'un donateur faisant l'objet d'une telle mesure.
6. **Tracer de façon immuable** chaque contrôle de gel — correspondance, absence de correspondance ou impossibilité de contrôle — dans un journal protégé par une chaîne de hachage, et **conserver, séparément du journal, les éléments permettant de motiver une décision** sur une correspondance signalée : valeur effectivement comparée, entrée du registre rapprochée, programme de sanction, score et seuil appliqués.
7. **Tenir à jour automatiquement** le registre national des mesures de gel publié par la Direction générale du Trésor.
8. **Donner au responsable de la conformité un espace de travail dédié et complet** : traitement des alertes de correspondance (avec traçabilité obligatoire des informations transmises à la Direction générale du Trésor), présentation des éléments de décision — ce qui a été criblé face aux entrées du registre rapprochées — et des décisions déjà rendues sur le même sujet, tableau de bord donnant une vue d'ensemble des contrôles des registres pour toutes les associations, et accès au journal d'audit immuable. Cet espace est cloisonné par redirection automatique dans les deux sens.
9. **Rendre visible tout contrôle de gel qui n'a pas pu être effectué**, par une catégorie d'alerte distincte des correspondances signalées : un criblage empêché — registre non chargé, dirigeants absents du dossier, incident technique — n'apparaissait auparavant sur aucun écran.
10. **Fermer une voie par laquelle le cloisonnement de la fonction conformité pouvait être contourné** : jusqu'au 20 août 2026, une personne non authentifiée pouvait s'attribuer elle-même le rôle de responsable de la conformité à la création d'un compte, et accéder ainsi à l'espace de conformité. La faille est corrigée ; elle est exposée en section 3, épique E1.
11. **Ouvrir l'entrée en relation aux associations dont le numéro RNA n'est pas connu**, par la saisie de leur seul numéro SIREN — cas symétrique de celui déjà traité des associations dépourvues de numéro SIREN. Aucune vérification n'est déplacée : le numéro saisi est déclaré, et la vérification reste portée par la consultation des registres conduite par le curateur.

---

## 3. Par épique

### Épique E1 — Rôle et accès du responsable de la conformité

**Ce qui a été livré**

Un rôle de responsable de la conformité distinct de tous les autres rôles de la plateforme (opérateur, association, donateur). Ce rôle est non cumulable : un même compte ne peut pas cumuler cette fonction avec une autre. Le compte est provisionné séparément de l'onboarding habituel.

L'accès aux informations et aux écrans de conformité — liste des alertes, dossiers de correspondance, journal d'audit — est réservé exclusivement à ce rôle. Toute tentative d'accès par un autre profil est rejetée. La séparation est bidirectionnelle : le responsable de la conformité n'a pas accès aux écrans de modération des dossiers.

Au cours de ce sprint, les écrans de traitement des alertes de gel ont été construits (voir épique E4), puis complétés par un espace de travail complet : tableau de bord centralisé (résumé des alertes, contrôles des registres pour toutes les associations, journal d'audit récent), règles de routage étanches dans les deux sens, et contrôles automatisés couvrant les scénarios de routage et d'accès aux données de conformité. La restriction d'accès par rôle aux points d'entrée du serveur demeure une propriété de la configuration de sécurité de la plateforme : elle n'est pas couverte par un contrôle automatisé, l'infrastructure de test ne prenant pas en charge ce type de vérification. La désignation formelle de la personne physique responsable et son inscription dans le référentiel de déclaration TRACFIN sont des actes hors plateforme, en cours.

**Complément du 21 août 2026 — une voie de contournement, constatée et corrigée le 20 août 2026**

L'affirmation ci-dessus n'était pas vérifiée jusqu'au 20 août 2026, et la commission doit en être
informée. Un audit de sécurité a établi que le rôle demandé lors de la création d'un compte n'était
soumis à aucune restriction : les trois voies publiques d'inscription acceptaient indifféremment
n'importe quel rôle, y compris celui de responsable de la conformité. Une personne non authentifiée
disposant d'une adresse de courriel valide pouvait donc s'attribuer ce rôle et accéder en lecture à
l'espace de conformité — alertes de gel, identités des donateurs criblés, consultations de registres
et journal d'audit.

Le cloisonnement décrit plus haut n'était pas en défaut : les refus par rôle fonctionnaient. La
faille se situait en amont, dans l'attribution du rôle — la plateforme vérifiait qui portait le
rôle, non comment il avait été obtenu.

Trois éléments en bornent la portée et en décrivent la suite. **Aucune donnée réelle n'était
exposée** : la plateforme n'est pas déployée, aucun don n'a été encaissé, aucune alerte réelle n'a
été émise, et aucune exploitation n'a été constatée. **La faille est corrigée** : les rôles de
conformité et de modération sont désormais refusés sur les trois voies publiques, refus appliqué à
la fois à la réception du formulaire et dans le service d'authentification, et ces comptes ne
peuvent être créés que par la procédure d'amorçage réservée à l'exploitation. **Une limite
subsiste** : la plateforme ne sait pas révoquer un jeton d'accès individuel, de sorte que
l'exclusion immédiate d'un compte de conformité compromis passerait par une rotation du secret de
signature, invalidant toutes les sessions. Ce dernier point n'est pas corrigé.

Le constat, son chemin d'exploitation et l'état de sa remédiation figurent au rapport
`docs/security/audit-2026-08-20.md` (constat C1), qui fait autorité.

**Implications fonctionnelles**

Aucun opérateur de la plateforme ne peut accéder aux dossiers sensibles de conformité. La personne responsable de la conformité, à l'inverse, ne peut pas intervenir dans la modération des associations. Cette séparation traduit l'exigence légale d'isolation des fonctions (art. L. 561-32 CMF).

**Exigence couverte** : Responsabilité n° 1 — Désignation des responsables et cloisonnement des accès. *(Partiellement — point d'entrée technique livré ; désignation formelle et référentiel TRACFIN en cours.)*

---

### Épique E2 — Classification des risques et mesures de vigilance

**Ce qui a été livré**

Un champ de niveau de risque (bas, standard, élevé) attaché à chaque association et à chaque don. Un document interne de classification définissant, pour chaque niveau, les mesures de vigilance applicables, les documents requis et la fréquence des révisions — en référence aux articles L. 561-5 à L. 561-10-2 du code monétaire et financier. Ce document est versionné et toute modification laisse une trace datée.

**Implications fonctionnelles**

Toute modification de la politique de classification requiert une validation explicite et est enregistrée dans l'historique du logiciel. Le niveau de risque d'une association détermine la fréquence de révision de son dossier (3 ans pour le niveau bas, 2 ans pour le standard, 1 an pour le niveau élevé) et la liste des documents exigibles.

**Complément du 21 août 2026 — trois précisions sur l'état réel de cette responsabilité.**

*La retenue sur l'attribution d'un niveau n'est pas un verrou logiciel.* Les versions antérieures du présent document indiquaient qu'un niveau différent de « standard » ne pouvait être attribué qu'une fois le document de classification approuvé. Cette formulation décrit une règle d'exploitation et non un contrôle programmé. En réalité, **aucun écran ni aucun point d'entrée du serveur ne permet aujourd'hui d'attribuer un niveau de risque** : le champ est créé à la valeur « standard » et seul un accès direct à la base pourrait le modifier. La date d'adoption du document est lue au démarrage et inscrite au journal technique, mais elle **ne conditionne aucun traitement**. La retenue constatée tient donc à l'absence de la fonctionnalité, non à une garantie technique ; le verrou restera à écrire le jour où l'attribution sera développée.

*Une révision du document de classification a été rédigée, et n'est pas en vigueur.* Une version `2026-08-v2` a été rédigée le 18 août 2026. Aucun environnement ne la charge : le logiciel applique et estampille la version `2026-08-v1`, à laquelle se rapportent les fréquences de révision citées ci-dessus. La révision ramènerait le document au strict exigé par la réglementation — retrait des fréquences chiffrées de réexamen au profit de l'obligation de mise à jour continue (art. L.561-6 al. 2 CMF) et du réexamen sur événement, retrait de deux pièces non imposées, reformulation du bénéficiaire effectif sur l'art. R.561-3 CMF dans sa rédaction issue du décret n° 2024-720 du 5 juillet 2024, et affirmation du niveau standard comme niveau par défaut, le niveau faible devenant un allègement à justifier client par client. Le détail figure à la fiche *E2 — Correspondance entre le niveau de risque et les mesures de vigilance*, point 4.1.

*Une divergence sur l'adoption est signalée sans être tranchée.* La version en vigueur porte une date d'adoption renseignée — 7 août 2026 — la révision porte la mention « à valider par le conseil », et le présent document comme le suivi de projet décrivent l'adoption comme un prérequis non satisfait. Ces trois énoncés ne peuvent être simultanément exacts ; l'arbitrage figure en section 7.3.

**Exigence couverte** : Responsabilité n° 2 — Classification des risques et procédures de vigilance écrites. *(Partiellement — infrastructure technique livrée ; document de classification à approuver par le conseil avant attribution de niveaux différenciés.)*

---

### Épique E3 — Entrée en relation et vérification de l'association

**Ce qui a été livré**

Cinq contrôles couvrant le processus de vérification d'une association avant l'ouverture de la collecte :

1. **Vérification dans les registres publics** — consultation des registres officiels pour confirmer l'existence légale, identifier les représentants légaux et capter la catégorie juridique INSEE de l'association. Ces informations alimentent directement le contrôle de gel des avoirs (épique E4) et le contrôle de périmètre décrit au point suivant.

   L'identification ne dépend d'aucun numéro SIREN. Une association régulièrement déclarée peut n'en avoir aucun, celui-ci n'étant attribué que sur demande : la première consultation interroge donc le registre national des entreprises par le numéro RNA, et l'enregistrement retenu doit correspondre exactement à ce numéro. L'absence d'une association de ce registre n'est pas interprétée comme une inexistence — il ne recense que les titulaires d'un SIREN — mais comme un statut indéterminé ; le statut d'activité peut alors être établi par le Journal officiel des associations. Les avis du Journal officiel sont demandés du plus récent au plus ancien, ordre dans lequel un avis de dissolution se trouve nécessairement. *(Mise à jour du 26 novembre 2026 : jusqu'à une correction livrée dans le code ce jour et non encore déployée, ce paragraphe ne se vérifiait pas. Le numéro RNA figure dans une rubrique de « compléments » de la réponse du registre national des entreprises, et le contrôle le cherchait au premier niveau : pour un dossier identifié par son numéro RNA, aucun enregistrement n'était retenu — ni SIREN résolu, ni consultation du fichier Sirene et des annonces civiles et commerciales, ni catégorie juridique, donc un verdict de périmètre « indéterminé », non bloquant ; pour un dossier identifié par son numéro SIREN, le numéro RNA n'était pas lu et le Journal officiel n'était pas consulté. Les consultations antérieures, inaltérables, restent incomplètes tant que le curateur n'en déclenche pas une nouvelle. Voir le point 4.2 quater de la fiche E3 — Contrôle des registres publics.)*

2. **Vérification du périmètre loi de 1901** — contrôle, à partir de la catégorie juridique INSEE, que l'association relève bien du régime de la loi de 1901. Le périmètre accepté couvre l'ensemble des formes déclarées de la famille INSEE `92` : association déclarée (`9220`), entreprises d'insertion par l'économique (`9221`), association intermédiaire (`9222`), groupement d'employeurs (`9223`), association reconnue d'utilité publique (`9230`) et association de droit local d'Alsace-Moselle (`9260`). En sont exclues l'association non déclarée (`9210`, dépourvue de personnalité morale) et la congrégation (`9240`, régime cultuel distinct), ainsi que toute catégorie extérieure à cette famille — fondations, partis politiques, syndicats, sociétés commerciales. Ce verdict qualifie la forme juridique et rien d'autre ; l'adéquation de l'objet de l'association relève de l'examen de l'opérateur. Le verrou s'applique également aux dossiers identifiés par leur seul numéro RNA, dont la catégorie juridique est accessible.

3. **Identification des bénéficiaires effectifs** — recueil et documentation des personnes physiques exerçant le contrôle effectif de l'association au sens de l'article R. 561-1 CMF. Ces personnes sont également soumises au filtrage de gel des avoirs.

4. **Non-délégation des diligences à un prestataire** — confirmation documentée que les vérifications LCB-FT de la plateforme sont menées indépendamment des vérifications réalisées par les prestataires de paiement (Mollie). Les données transmises par ces prestataires ne se substituent pas aux diligences propres de la plateforme. *Depuis le 2 novembre 2026, chaque association porte un prestataire de paiement (Mollie ou HelloAsso), HelloAsso étant attribué par défaut à toute nouvelle association ; HelloAsso est intégré en mode clés d'API, mais l'analyse de non-délégation ne porte que sur Mollie : elle n'a pas été formellement conduite pour HelloAsso (point ouvert).*

5. **Verrou de vérification avant ouverture de collecte** — la publication d'une campagne est conditionnée à l'achèvement de la vérification KYB de l'association. Ce verrou est automatique et ne peut pas être contourné.

**Implications fonctionnelles**

Une association ne peut pas ouvrir sa collecte sans que son existence légale, son périmètre et ses bénéficiaires effectifs aient été vérifiés. La vérification est à l'initiative de l'opérateur (curateur) mais ne peut pas être contournée par l'association. Les données fournies par les prestataires externes ne dispensent pas la plateforme de ses propres obligations de diligences.

Deux verrous sont **bloquants** et non seulement informatifs : une entité établie hors du périmètre de la loi de 1901 ne peut pas être approuvée, et l'approbation exige qu'au moins un représentant légal ait été retenu au dossier. Le verrou de périmètre s'applique à tous les dossiers dont la catégorie juridique est connue, y compris ceux identifiés par leur seul numéro RNA.

En revanche, l'absence de bénéficiaire effectif **au sens strict** — hors fonctions dirigeantes — ne bloque pas à elle seule l'approbation : l'article R. 561-3 du code monétaire et financier assimilant tout dirigeant d'association à un bénéficiaire effectif, l'exigence d'un représentant légal satisfait l'obligation d'identifier une personne physique. Toutes les personnes physiques retenues, quelle que soit leur catégorie, sont filtrées contre le registre des mesures de gel.

**Complément du 21 août 2026 — l'entrée en relation par un numéro SIREN auto-déclaré**

Le point 1 ci-dessus décrit l'affranchissement du numéro SIREN comme préalable à l'identification.
Depuis le 18 août 2026, le cas symétrique est ouvert : une association qui détient un numéro SIREN
mais dont le numéro RNA n'est pas connu peut créer son compte en saisissant elle-même ce numéro.
Trois points sont portés à la connaissance de la commission.

**Aucune vérification n'est déplacée ni allégée.** La création du compte enregistre une déclaration ;
elle ne consulte aucun registre. La vérification reste entièrement portée par la consultation des
registres conduite par le curateur lors de l'instruction du dossier, et le verrou de vérification
avant ouverture de collecte garantit qu'aucune collecte ne s'ouvre sur un dossier non instruit.

**L'unicité du numéro SIREN est assurée par le logiciel, non par la base de données.** Un numéro déjà
enregistré est refusé à la création d'un compte, les deux emplacements où il peut être stocké étant
examinés. Aucune contrainte de schéma ne double ce contrôle : un enregistrement effectué par un
autre chemin n'est pas couvert. La voie d'entrée par numéro RNA conserve son comportement antérieur
et n'oppose aucun refus en cas de doublon. *(Mise à jour du 26 novembre 2026 : ce n'est plus le cas. La création d'un compte par numéro SIREN retrouve désormais, côté serveur, le numéro RNA que le registre national des entreprises associe à ce SIREN, et en fait l'identifiant principal du dossier — le SIREN restant conservé à part ; cette consultation ne vérifie rien. Un numéro RNA déjà porté par une autre association — choisi ou ainsi retrouvé — est refusé à la création du compte, par le logiciel seul, sans contrainte de la base de données. Un doublon reste possible lorsque le premier dossier porte le numéro SIREN comme identifiant — dossier créé avant ce jour, ou registre injoignable à sa création — et que la même association s'inscrit ensuite par son numéro RNA.)*

**Deux écarts de conception avaient été signalés ; le premier est corrigé depuis.** La garantie de correspondance exacte énoncée au point 1
— un enregistrement du registre des entreprises n'est retenu que si son numéro RNA correspond
exactement à celui du dossier — n'a pas d'équivalent sur la voie du numéro SIREN : le premier
enregistrement retourné par le moteur de recherche est retenu sans vérification de son numéro. Par
ailleurs, la consultation du Journal officiel s'effectuant sur le numéro RNA, une association
identifiée par son seul numéro SIREN dont l'enregistrement ne porte aucun numéro RNA échappe à cette
consultation : ni publication ni avis de dissolution ne sont recherchés pour elle. Ces deux écarts
n'ont produit aucune erreur constatée ; ils sont repris en section 7.2 comme développements
restants. *(Mise à jour du 18 septembre 2026 : le premier de ces deux écarts — la correspondance
exacte sur la voie du numéro SIREN — est corrigé ; voir le complément du 18 septembre 2026
ci-dessous. Le second demeure.)* *(Mise à jour du 26 novembre 2026 : le second écart est refermé pour les associations dont le registre connaît un numéro RNA — retrouvé à la création du compte ou lu lors de la consultation du curateur, une fois la correction de lecture déployée ; il demeure pour celles auxquelles le registre n'en associe aucun.)* Le premier importe parce qu'un enregistrement erroné entraînerait un verdict de périmètre
et un périmètre de criblage portant sur la mauvaise personne morale.

**Complément du 18 septembre 2026 — l'identifiant capté à la création de compte**

La création de compte propose à l'association de se chercher dans le Journal officiel des
associations ; le numéro retenu au dossier était le champ `numero_rna` de l'annonce trouvée.

Ce champ ne porte un numéro RNA que pour les annonces publiées après la création du répertoire
(2009-2010). Pour les annonces antérieures il porte le numéro d'ordre de l'annonce dans son numéro
de parution, préfixé `ASS`, et ce numéro d'ordre recommence à chaque parution. Relevé du
18 septembre 2026 : la valeur `ASS01469` est portée par 806 annonces appartenant à des associations
distinctes, et 3 198 411 des 5 189 401 annonces du jeu de données — 62 % — portent une valeur de
cette forme. Une telle valeur n'identifie aucune personne morale.

**Conséquence sur les contrôles.** N'étant pas reconnue comme un numéro RNA, cette valeur était
traitée comme un numéro SIREN : elle empruntait donc la voie sur laquelle, ainsi que l'expose le
complément du 21 août 2026, la correspondance exacte n'est pas vérifiée et le premier enregistrement
retourné par le moteur de recherche est retenu. La consultation du Journal officiel, qui s'effectue
sur le numéro RNA, n'avait pas lieu pour ces dossiers. **Aucun dossier existant n'est concerné** :
aucune association enregistrée à ce jour ne porte une valeur de cette forme, et aucune reprise de
données n'est nécessaire.

**Ce qui a été corrigé le 18 septembre 2026**, à la création de compte : une valeur qui n'est pas un
numéro RNA n'est plus présentée comme telle ni enregistrée ; le numéro RNA est recherché au registre
national des entreprises à partir du nom et du code postal portés par l'annonce, et n'est retenu que
si un seul numéro y répond ; à défaut la création s'interrompt sans rien enregistrer. Ce registre ne
recensant que les titulaires d'un numéro SIREN, cette recherche n'aboutit que pour les associations
qui en détiennent un : pour les autres, l'interruption est l'issue ordinaire et non le cas limite.
Un second défaut, sans effet sur les données enregistrées mais qui empêchait l'entrée en relation, a
été corrigé au passage : toute recherche par un nom comportant une apostrophe échouait.

**Deux corrections complémentaires ont été apportées le même jour, côté serveur.** Le format de
l'identifiant y est désormais contrôlé : une valeur qui n'est ni un numéro RNA ni un numéro SIREN est
refusée à la création comme à la mise à jour du profil, de sorte qu'une requête adressée directement
au serveur ne contourne plus la règle de l'écran. Et le contrôle des registres n'interprète plus une
telle valeur comme un numéro SIREN : les deux clés restent alors absentes et le contrôle se déclare
inexploitable plutôt que de chercher au hasard.

**L'écart de correspondance exacte signalé le 21 août 2026 est fermé.** La voie du numéro SIREN
n'accepte plus l'enregistrement le mieux classé par le moteur de recherche : elle retient uniquement
celui dont le numéro SIREN est exactement celui du dossier, comme le faisait déjà la voie du numéro
RNA. En l'absence de correspondance, aucune donnée n'est retenue. C'était le mécanisme par lequel
l'anomalie ci-dessus produisait ses effets.

**Un point reste ouvert.** Le registre national des entreprises ne
recensant que les titulaires d'un numéro SIREN, une association qui n'en détient aucun et dont les
annonces sont antérieures à 2010 ne peut plus créer son compte : son numéro RNA n'est retrouvable
par aucune des sources consultées — aucune des cinq annonces anciennes éprouvées le 18 septembre
2026 n'a pu être résolue. Cette restriction est en tension avec le point 2 ci-dessus, qui inclut les
dossiers identifiés par leur seul numéro RNA ; elle est portée à l'arbitrage en section 7.3.

**Complément du 8 décembre 2026 — le numéro SIREN ajouté depuis le profil** *(non encore déployé)*

Une association inscrite par son numéro RNA peut désormais donner son numéro SIREN dans le champ
facultatif « SIREN, si votre association en a un » de son profil, y compris après la vérification de
son dossier tant qu'aucun numéro n'est enregistré ; un numéro enregistré sur un dossier vérifié ne
peut plus être modifié, et un champ vidé ne l'efface jamais. Le numéro doit compter neuf chiffres ;
il est refusé s'il est déjà porté par une autre association (par le logiciel, sans contrainte de la
base de données) ou si le registre national des entreprises le rattache à un autre numéro RNA — sans
garantie : un registre muet ou injoignable laisse passer le numéro. Ce numéro n'est pas revu par le
curateur avant sa prochaine consultation des registres. Voir le point 4.2 quinquies de la fiche E3 —
Contrôle des registres publics.

**Complément du 9 décembre 2026 — numéro SIREN d'une association identifiée par ce numéro, repli de
la facturation** *(non encore déployé)*

Une association identifiée par son numéro SIREN ne peut enregistrer dans ce champ que ce même
numéro : tout autre est refusé par le serveur, et l'écran le présente prérempli et verrouillé. La
facturation par Qonto (émission des factures livrée le 9 décembre 2026, non encore déployée) transmet
à Qonto, avant chaque facture, le numéro SIREN du dossier ; à défaut celui conservé par la consultation des registres figée par la décision du
curateur, ou par la plus récente s'il n'y a pas de décision, relu à chaque fois, jamais recopié dans
le dossier ni soumis à l'association pour confirmation ; à défaut le numéro RNA.
Voir le point 4.2 quinquies de la fiche E3 — Contrôle des registres publics.

**Complément du 12 octobre 2026 — suivi du dossier chez le prestataire de paiement**

Le parcours d'ouverture du compte bancaire a été refondu le 12 octobre 2026. Trois points sont
portés à la connaissance de la commission ; le détail figure dans la fiche *E3 — Non-délégation*,
point 4.5, et dans la fiche *Suivi de l'état du dossier de l'association chez le prestataire de
paiement*, hors dispositif LCB-FT.

**L'état du dossier chez le prestataire est désormais suivi activement.** La plateforme le relit à
l'affichage de l'espace de l'association (au plus toutes les cinq minutes), par une consultation
périodique automatique (toutes les cinq minutes ; toutes les heures pour un dossier resté « à
compléter » depuis plus de sept jours) et à la demande de l'association (au plus toutes les trente
secondes). Cette consultation est désactivée en développement et en recette, activée dans la
configuration de production. Seuls des indicateurs d'état de la connexion sont enregistrés :
**aucune donnée d'identification ne revient du prestataire vers le dossier tenu par CommonLink**,
et la conclusion de la fiche *Non-délégation* est inchangée. Le verrou d'ouverture de collecte est
lui aussi inchangé.

**Écart ouvert — la perte de validation d'un compte qui encaisse déjà n'est pas détectée.** Dès
qu'un compte est validé par le prestataire et autorisé à encaisser, la plateforme cesse de
consulter le prestataire pour lui. Cette limite est antérieure au 12 octobre 2026 — la consultation
cessait alors dès la validation, autorisation d'encaisser ou non — ; elle a été rendue explicite et
restreinte à cette date. Si le prestataire retirait ensuite sa validation, la plateforme
ne le constaterait pas, n'émettrait aucune alerte et laisserait les collectes ouvertes de son côté.
Ce choix est délibéré : l'enregistrement automatique d'une régression couperait automatiquement les
collectes, à rebours de l'orientation du 9 octobre 2026 selon laquelle une régression doit être
signalée à la conformité et tranchée par un humain. La manière de concilier les deux n'est pas
tranchée ; **tant qu'elle ne l'est pas, l'écart demeure**. Seule la rupture du lien technique avec
le compte de l'association chez le prestataire est détectée et suspend la collecte, comportement
antérieur. Aucun changement d'état du dossier chez le prestataire n'est inscrit au journal d'audit.

**Deux inscriptions nouvelles au journal d'audit.** Le téléchargement par l'association de ses
propres pièces, désormais proposé pour qu'elle les dépose elle-même chez le prestataire, et sa
déclaration d'avoir rempli elle-même son dossier chez le prestataire, sont inscrits au journal —
sans adresse IP ni identification du navigateur pour la déclaration. Cette déclaration ne débloque
rien et n'établit pas qui a rempli le dossier. Le paiement test de 0,01 € que le prestataire exige
pour achever sa validation est une consigne donnée à l'association : la plateforme ne le détecte
pas et ne l'enregistre pas.

**Complément du 2 novembre 2026 — prestataire de paiement attribué par association**

Chaque association porte désormais un prestataire de paiement : Mollie ou HelloAsso. Les associations existantes restent sur Mollie ; depuis le 2 novembre 2026, une nouvelle association reçoit HelloAsso par défaut, et Mollie ne lui est attribué que par le curateur, à sa demande. *(Complément du 27 novembre 2026, livré dans le code, non encore déployé : aucune association n'encaisse plus par Mollie, constat de l'équipe à cette date. Les trois traitements automatiques propres à Mollie sont désactivés dans tous les environnements : la consultation périodique du dossier (fiche « Suivi de l'état du dossier de l'association chez le prestataire de paiement »), le rattrapage des dons Mollie dont la notification n'est jamais arrivée, et le renouvellement anticipé de l'autorisation d'accès au compte Mollie. Tant qu'ils sont désactivés, un don Mollie dont la notification se perd reste en attente, et une autorisation Mollie révoquée n'est découverte qu'au don suivant. Ils se réactivent par configuration et doivent l'être avant de rattacher de nouveau une association à Mollie.)* **HelloAsso est intégré en « mode clés d'API »** : l'association colle dans CommonLink la clé d'API (identifiant et secret) issue de son espace d'administration HelloAsso. Le secret ne sert qu'une fois, à obtenir les jetons d'accès, et n'est jamais conservé, journalisé ni restitué (contrôlé automatiquement) ; seule l'heure à laquelle il est écarté est enregistrée. Sont conservés l'identifiant de la clé (non secret) et les jetons, chiffrés au repos (AES-256-GCM, même clé que les jetons Mollie).

- *Vérification de la clé, avant toute liaison* : la plateforme identifie l'unique organisation HelloAsso atteinte par la clé, lit son éligibilité et contrôle qu'il s'agit de l'association vérifiée sur CommonLink — même numéro RNA lorsque les deux côtés en ont un (un RNA différent est refusé même à nom identique), à défaut même nom après normalisation (casse, accents, ligatures, ponctuation, espaces). Une organisation non concordante ne peut pas être liée ; rien n'est enregistré à ce stade. *(Complément du 26 novembre 2026, livré dans le code, non encore déployé : le numéro RNA de l'association est son identifiant lorsqu'il s'agit d'un numéro RNA, à défaut le premier numéro RNA trouvé dans la consultation des registres qui a fondé la décision de vérification, puis dans la dernière consultation — une consultation sans numéro RNA, comme toutes celles antérieures au 26 novembre 2026, ne masque jamais une consultation plus récente qui en porte un. Le numéro RNA communiqué par HelloAsso provient des pièces fournies à HelloAsso par l'organisation ; CommonLink ne le vérifie pas, et sa concordance n'est pas une preuve plus forte que celle du nom. HelloAsso ne communique aucun numéro SIREN. En cas de discordance, l'association voit le motif et les deux numéros RNA connus. Une organisation HelloAsso ne peut être liée qu'à une seule association : tant qu'une association la détient — liaison active, rompue ou déconnectée — toute autre association est refusée, à la vérification comme à la confirmation, et une contrainte de la base de données l'impose. Limite : l'association qui la détient libère l'organisation si elle relie ensuite une autre organisation HelloAsso, son dossier ne gardant trace que de la dernière. Chaque vérification atteignant HelloAsso, réussie ou non, est inscrite dans un journal d'exploitation distinct du journal de conformité, sans secret ni jeton, consultable par le curateur sous forme de statistiques ; sa durée de conservation n'est pas encore fixée.)*
- *Mandat* : la liaison exige l'acceptation, par l'association, du texte suivant (version `helloasso-mandate-v2-2026-10-28`) : « Au nom de l'association, j'autorise CommonLink à utiliser l'accès ouvert par cette clé uniquement pour créer les paiements de nos campagnes CommonLink, suivre ces paiements et vérifier que HelloAsso accepte les paiements pour notre association. Je peux retirer cet accès à tout moment. » L'acceptation est inscrite au journal de conformité (`HELLOASSO_MANDATE_ACCEPTED` : version, identifiant de l'organisation, identifiant de clé masqué ; auteur = l'utilisateur, sans adresse IP ni identification du navigateur). La déconnexion par l'association efface les jetons et est journalisée (`HELLOASSO_DISCONNECTED`).
- *Éligibilité* : la collecte par HelloAsso n'est possible que si la liaison est active **et** que HelloAsso déclare l'organisation éligible à l'encaissement (`isCashInCompliant`), relu à la liaison, à la demande de l'association (au plus une fois par minute), à son retour sur sa page, toutes les deux heures tant que l'organisation n'est pas éligible, une fois par jour lorsqu'elle l'est, et après toute notification d'organisation reçue de HelloAsso. Aucun paiement test n'est utilisé pour sonder l'éligibilité. La vérification de l'organisation elle-même (association, pièces, représentants) est conduite par HelloAsso, en qualité de prestataire de services de paiement ; les diligences propres de CommonLink (vérification KYB de l'association, filtrage de gel des avoirs des donateurs, etc.) sont inchangées et restent des prérequis, comme pour Mollie. L'analyse de non-délégation n'a pas été formellement conduite pour HelloAsso (point ouvert, section 7.2).
- *Association non prête* : une association rattachée à HelloAsso dont la liaison n'est pas active ou dont l'organisation n'est pas éligible voit sa publication refusée (`BANK_NOT_CONNECTED` sans liaison ou après déconnexion, `BANK_CONNECTION_BROKEN` pour une liaison rompue, `BANK_KYC_INCOMPLETE` tant que l'éligibilité est en attente ou suspendue) ; son widget et sa page publique affichent la collecte comme indisponible, et tout don est refusé avant la création d'un donateur invité.
- *Dons* : un paiement HelloAsso n'est créé que pour un don réel (montant en centimes, indication de don, pages de retour, référence publique du don en métadonnée) ; les champs du payeur ne sont pré-remplis que s'ils respectent les règles documentées par HelloAsso, appliquées au plus strict (un nom hors du jeu de caractères documenté, par exemple « Jérôme », n'est pas pré-rempli : le donateur le saisit lui-même sur la page HelloAsso), jamais la date de naissance. Un don n'est confirmé qu'après relecture du paiement auprès de HelloAsso — jamais sur la foi du navigateur ni du contenu d'une notification ; il est payé lorsque l'état du paiement chez HelloAsso est « Authorized » (ou « Registered »). Le reçu fiscal imprime le moyen de paiement HelloAsso (fiche E5).
- *Notifications* : une adresse par association, porteuse d'un jeton opaque ; elles ne sont acceptées que depuis les adresses IP d'émission de HelloAsso (ce mode ne prévoit aucune signature). Tout événement d'organisation est d'abord filtré : un événement étranger aux paiements de CommonLink est ignoré sans que son contenu soit enregistré ni journalisé, et sans même que sa réception soit consignée. Seule une notification reconnue (paiement d'un don de CommonLink, ou événement d'organisation reçu sur l'adresse de l'association) fait consigner sur la liaison l'heure de sa réception, qui sert à indiquer à l'association que ses notifications parviennent bien à CommonLink. Un don confirmé que HelloAsso signale ensuite remboursé, en cours de remboursement ou contesté déclenche une alerte technique et une inscription au journal de conformité (`HELLOASSO_PAYMENT_REVERSED` : référence du paiement, état, et, pour un don confirmé depuis le 10 novembre 2026, l'étape de mise à disposition où il en était — une seule inscription par don, l'alerte étant renouvelée à chaque signalement), **lorsque la notification de HelloAsso permet d'identifier le don** (référence publique du don en métadonnée) : la documentation de HelloAsso ne garantit pas cette métadonnée sur une notification de remboursement, et le rattrapage ne relit pas les dons déjà confirmés. Depuis le 10 novembre 2026, le suivi quotidien des versements relit en revanche chaque don HelloAsso confirmé tant que son argent n'est pas arrivé sur le compte de l'association, et y détecte aussi un remboursement ou une contestation (fiche `mise-a-disposition-fonds-helloasso.md`) — un remboursement non identifié survenant après cette arrivée, ou sur un don confirmé avant cette date, n'est donc toujours pas détecté (point ouvert, à vérifier sur l'environnement de test de HelloAsso) ; CommonLink n'a pas de modèle de remboursement (reçu et preuve sur la chaîne déjà émis) : le cas est traité par un humain.
- *Rattrapage* : un don HelloAsso en attente est relu de 15 à 45 minutes après sa création, puis abandonné sans écriture ; un don confirmé par ce rattrapage lève une alerte de notification manquée et affiche à l'association un avertissement « notification manquante ».
- *Renouvellement de l'accès* : un seul renouvellement à la fois par association, renouvellement programmé hebdomadaire ; un jeton de renouvellement refusé par HelloAsso marque la liaison comme rompue et l'association en est avertie une fois par courriel — la collecte cesse jusqu'à ce qu'une nouvelle clé soit collée.

Les scénarios de bout en bout sur l'environnement de test de HelloAsso restent à dérouler manuellement par l'équipe ; la documentation de HelloAsso ne précise pas la portée de sa limite de fréquence d'authentification.

Le changement de prestataire est réservé au curateur (ou à l'administrateur), sur motif obligatoire. Il est inscrit au journal de conformité (`PAYMENT_PROVIDER_CHANGED` : ancien et nouveau prestataire, motif, compte du curateur) et notifié à l'association par courriel, sans le motif. La connexion Mollie existante est conservée, mais n'est plus consultée ni renouvelée tant que l'association n'est plus rattachée à Mollie. Les paiements déjà engagés restent suivis auprès de Mollie quel que soit le prestataire courant. Le suivi du dossier chez le prestataire décrit ci-dessus ne concerne que les associations rattachées à Mollie.

**Exigence couverte** : Responsabilité n° 3 — Entrée en relation et vérification de l'association. *(Partiellement — vérifications à l'entrée livrées ; surveillance périodique et révision des dossiers existants restent à compléter.)*

---

### Épique E4 — Gel des avoirs

**Ce qui a été livré**

Huit composants couvrant l'ensemble du processus de contrôle des avoirs gelés :

1. **Service de filtrage** — moteur de comparaison des noms contre le registre national des mesures de gel publié par la Direction générale du Trésor. Ce registre consolide les mesures françaises, européennes et onusiennes applicables en France.

2. **Journal immuable des contrôles** — chaque contrôle de gel (résultat positif, négatif ou impossible) est inscrit dans un journal protégé par une chaîne de hachage SHA-256. Aucune entrée ne peut être modifiée ou supprimée sans que l'altération soit détectable. Les noms des personnes filtrées ne figurent jamais dans les journaux applicatifs.

3. **Mise à jour automatique du registre** — le registre de gel est synchronisé automatiquement à intervalle configurable. En cas d'indisponibilité du registre officiel, le dernier registre connu est conservé et le service continue d'opérer (conception dite « fail-open » pour la synchronisation, distincte de la conception bloquante du filtrage lui-même). **Complément du 21 août 2026** : le déclencheur des exécutions périodiques était hébergé dans le composant de configuration de la chaîne de blocs, lequel est désactivé lorsque la plateforme fonctionne avec une chaîne simulée — configuration actuellement retenue en production par décision documentée. Hébergé là, il aurait emporté avec lui la mise à jour du registre, qui aurait cessé **silencieusement** : aucun échec n'aurait été enregistré, faute de tentative, et le registre se serait figé sans signal. Le déclencheur a été extrait dans un composant distinct, indépendant de l'état du composant blockchain, et les deux modifications ont été livrées ensemble — la situation décrite n'a existé dans aucune version déployée. Cette indépendance conditionne désormais la mise à jour du registre et est documentée comme telle dans le logiciel. **Complément du 17 décembre 2026** : une publication vide, sans date lisible, plus ancienne que le registre local, datée du futur, ou qui retirerait plus de 10 % des mesures est refusée et traitée comme un échec ; une publication partiellement illisible est appliquée sans retirer aucune mesure. Un échec ouvre une alerte dans l'espace de conformité, sans courriel. Aucune source de remplacement n'est consultée pendant une indisponibilité du registre officiel.

4. **Contrôle à l'entrée en relation** — lors de la validation du dossier d'une association par un opérateur, trois entités sont filtrées obligatoirement : l'association elle-même, ses représentants légaux, et chacun de ses bénéficiaires effectifs retenus. Une correspondance ou une impossibilité de contrôle bloque la validation sans possibilité de contournement. Les représentants légaux proviennent de deux sources cumulées — ceux identifiés dans les registres publics et ceux saisis au dossier par le curateur (composant 8) — et le contrôle n'est déclaré impossible sur ce périmètre que si les **deux** sources sont simultanément absentes.

5. **Contrôle à la création d'un don** — avant tout encaissement, le nom du donateur est filtré contre le registre. Une correspondance ou une impossibilité de contrôle bloque le paiement : aucune transaction n'est créée chez le prestataire de paiement (Mollie ou HelloAsso), aucun don n'est enregistré. **Complément du 18 août 2026** : la date de naissance, qui ne sert qu'à écarter les homonymes, est devenue **facultative** au formulaire de don et **n'est pas conservée** — la valeur saisie sert au filtrage puis est écartée, aucune ligne de don ne la porte, et le donateur en est informé sous le champ. La ville de naissance n'est plus demandée : aucun contrôle ne l'utilisait. Le contrôle lui-même est inchangé — il porte sur le nom — mais son résultat devient plus strict lorsque la date manque : faute de pouvoir comparer les années, **toutes** les correspondances de nom sont retenues et partent à l'examen humain. L'absence de cette donnée ne peut donc jamais rendre le dispositif plus permissif ; elle a pour contrepartie des refus opposés à de simples homonymes, et une charge de traitement accrue pour la fonction conformité. **Complément du 16 novembre 2026** : la décision « faux positif » du responsable de la conformité n'était pas lue par le contrôle du don — un homonyme restait refusé à chaque tentative, et chaque tentative ouvrait une nouvelle alerte. Elle lève désormais les correspondances examinées pour ce profil donateur (adresse électronique), selon la même règle qu'à l'entrée en relation ; une alerte de gel encore ouverte sur le profil suspend toute levée (fiche `E4-controle-gel-des-dons.md` § 4.5). Applicable à compter du déploiement de ce correctif.

6. **Traitement des alertes et information à la Direction générale du Trésor** — le responsable de la conformité dispose d'un espace dédié pour consulter les alertes générées par les contrôles de gel, les prendre en charge, et les clore avec une décision motivée. En cas de correspondance avérée, les informations de la notification à la Direction générale du Trésor (date, moyen, référence) doivent être renseignées avant la clôture. La notification elle-même est un acte humain hors système : la plateforme en trace la réalisation sans l'exécuter. **Complément du 17 août 2026** : une alerte de gel née d'un **don** est désormais poussée par courriel vers la boîte de la fonction conformité, et non plus seulement déposée dans l'espace de traitement. Le cycle de vie de l'alerte supposait un lecteur — hypothèse vraie à l'entrée en relation, où un opérateur instruit le dossier au moment du criblage, et fausse au don, où le donateur est refusé par un message neutre sans que personne ne soit devant un écran. Le courriel porte la référence de l'alerte, sa gravité et un lien de traitement ; il ne comporte **aucune donnée d'identité**, ni dans son corps ni dans son objet, la messagerie n'étant pas un canal à accès contrôlé. Le destinataire est une boîte de fonction et non une personne nommée, afin que l'alerte continue de parvenir à la fonction conformité indépendamment des changements d'effectif.

7. **Éléments de décision sur une alerte de correspondance** — la décision du responsable de la conformité n'était pas motivable : l'écran ne présentait que des données agrégées (« 3 correspondances, score maximal 0,93 »), sans indiquer quelle entrée du registre avait été rapprochée ni sur quelle valeur la comparaison avait porté. Chaque correspondance signalée produit désormais, dans une table de preuve **distincte du journal** — dont le jeu de champs reste inchangé —, une ligne par entrée rapprochée : partie contrôlée, valeur normalisée effectivement comparée, dénomination et numéro de l'entrée du registre, référence légale du programme de sanction, score, seuil, algorithme et version du registre consultée. Ces valeurs sont **figées au moment du criblage** et non lues à l'affichage, une entrée radiée du registre faisant sinon disparaître la preuve d'une décision passée. Pour le même motif, le re-criblage à la demande a été écarté comme source de preuve. Deux compléments : les criblages impossibles génèrent désormais une alerte de gravité **moyenne** — distincte de la correspondance signalée, qui est de gravité haute — et l'écran présente, à titre strictement informatif, les décisions déjà rendues sur le même sujet, sans qu'aucune alerte ne soit jamais clôturée ou masquée automatiquement.

8. **Saisie des représentants légaux comme bénéficiaires effectifs** — la liste des dirigeants publiée au Journal officiel des associations est vide pour la majorité des associations, notamment celles dépourvues de numéro RNA actif ; le contrôle de gel était alors déclaré impossible et l'approbation bloquée sans recours. Le dossier distingue désormais deux catégories de personnes physiques : les **représentants légaux** (président, trésorier, secrétaire, administrateurs) et les **bénéficiaires effectifs** stricts. Les premiers peuvent être saisis par le curateur d'après les pièces d'identification présentées par l'association, et cette saisie est obligatoire avant approbation. Les deux catégories sont soumises aux mêmes règles de chiffrement, d'audit et de conservation, et toutes deux sont filtrées contre le registre de gel. Cette assimilation des représentants légaux aux bénéficiaires effectifs s'appuie sur l'article R. 561-3 du code monétaire et financier, dans sa rédaction issue du décret n° 2024-720 du 5 juillet 2024. La saisie manuelle n'est pas une dispense de contrôle : elle en est la modalité, encadrée par un opérateur habilité, lorsque la source officielle est indisponible.

**Implications fonctionnelles**

- Aucune association dont un représentant ou un bénéficiaire effectif ferait l'objet d'une mesure de gel ne peut entrer en relation d'affaires avec CommonLink.
- Aucun don d'un donateur faisant l'objet d'une mesure de gel ne peut être encaissé.
- Toute correspondance déclenche une alerte visible uniquement du responsable de la conformité. Ni l'association ni le donateur ne sont informés de l'existence de cette alerte ni de sa teneur — cette confidentialité est une obligation légale (interdiction de divulgation, art. L. 561-19 CMF). L'acteur concerné reçoit uniquement un refus générique.
- Chaque résultat de filtrage est tracé dans un journal protégé contre la modification (dans les limites décrites par la fiche « Journal des contrôles de gel », § 4.2 et 4.3), permettant à un auditeur de reconstituer l'intégralité des contrôles effectués et la version du registre consultée à chaque moment.
- Un contrôle de gel qui n'a pas pu être effectué est désormais visible du responsable de la conformité, et non plus seulement journalisé. La distinction de gravité est délibérée : un criblage empêché signifie que la plateforme **ignore** s'il existe une correspondance, là où une correspondance signalée signifie qu'elle en a détecté une. **Rectification du 12 novembre 2026** : depuis la migration enregistrée le 26 août 2026 (canal de signalement de campagne), qui a redéfini par erreur la liste des origines d'alerte admises par la base sans y reprendre le criblage impossible, et jusqu'au déploiement de la correction écrite le 12 novembre 2026 (non encore déployée à cette date), ces alertes sont refusées par la base au moment de leur création ; le refus est seulement consigné dans les journaux techniques. Sur cette période, un criblage impossible est bien inscrit au journal d'audit, mais aucune alerte n'est présentée au responsable de la conformité. Un test exécuté sur la base réelle vérifie désormais que la liste admise par la base et la liste des origines prévues par le logiciel restent identiques ; il n'est exécuté que dans les campagnes de tests disposant d'une base PostgreSQL, pas au déploiement.
- Une correspondance signalée sur un donateur est portée activement à la connaissance de la fonction conformité, et non plus seulement mise à sa disposition. Deux limites sont à retenir : l'envoi est fait **au mieux** — la plateforme enregistre qu'elle a remis le message au serveur de messagerie, non qu'il est parvenu ni qu'il a été lu, la trace opposable de l'ouverture de l'alerte demeurant l'entrée du journal d'audit — et **aucune relance n'existe** lorsqu'une alerte reste non traitée. Un courriel manqué ramène donc la détection à la consultation spontanée de l'espace de traitement. Les alertes de criblage impossible, en particulier, ne déclenchent aujourd'hui aucune notification, alors qu'un contrôle empêché n'est pas un contrôle favorable ; cet écart est repris en 7.2.
- La plateforme met des éléments à disposition ; elle ne qualifie aucune correspondance. Aucune décision n'est prise automatiquement sur la base du criblage — la qualification demeure un acte humain motivé d'une personne physique désignée (point mentionné au regard de l'article 22 du RGPD).

**Points ouverts portés à la connaissance de la commission juridique**

La fiche *E4 — Preuve de correspondance* soulève six points que les livrables du sprint ne tranchent pas : des alertes déjà émises sont dépourvues d'éléments de preuve et cette preuve ne peut pas être reconstituée ; la conservation de la référence des entrées du registre repose sur une interprétation à valider ; le seuil et l'algorithme de rapprochement appellent une décision juridique ; l'articulation entre le droit d'information des articles 13 et 14 du RGPD et les dérogations LCB-FT n'est pas tranchée ; la simple consultation d'un dossier d'alerte n'est pas tracée ; la purge à cinq ans n'est pas réalisée.

**Ces points sont exposés, avec ce qu'ils conditionnent, aux sections 7.2 et 7.3**, qui font autorité et ne sont pas reprises ici afin qu'une seule liste soit tenue à jour. Les quatre premiers appellent un arbitrage de la commission et figurent en 7.3 ; les deux derniers — traçabilité de la consultation et purge — sont des développements restants et figurent en 7.2.

**Exigence couverte** : Responsabilité n° 4 — Gel des avoirs. *(Substantiellement réalisé — re-filtrage périodique automatique des associations déjà en relation d'affaires, procédure interne de notification DG Trésor et purge à cinq ans restent à formaliser ou à réaliser.)*

---

### Épique E5 — Surveillance des opérations atypiques et déclaration de soupçon

**Ce qui a été livré** : Rien dans ce sprint.

**Implications fonctionnelles** : La plateforme ne dispose pas encore de mécanisme de détection des comportements atypiques (fractionnement de dons, montants inhabituels, récurrence suspecte) ni de procédure de déclaration de soupçon à TRACFIN.

**Exigence couverte** : Responsabilité n° 5 — Surveillance des opérations atypiques et déclaration de soupçon. *(Non réalisé — planifié.)*

---

### Épique E6 — Conservation des documents et rapport annuel

**Ce qui a été livré** : Rien dans ce sprint.

**Implications fonctionnelles** : La plateforme ne dispose pas encore de procédure formalisée pour la conservation des documents pendant leur durée réglementaire (cinq ans post-relation d'affaires) ni pour l'établissement du rapport annuel de conformité.

**Exigence couverte** : Responsabilité n° 6 — Conservation des documents et rapport annuel. *(Non réalisé — planifié.)*

---

## 4. Tableau de statut global du dispositif

| Responsabilité | État au 21 août 2026 |
|---|---|
| 1 — Désignation des responsables et cloisonnement des accès | Partiellement réalisé — rôle technique, espace de travail complet du responsable (tableau de bord, registres, journal d'audit) et règles d'isolation dans les deux sens livrés ; une voie de contournement de l'attribution du rôle a été constatée et corrigée le 20 août 2026 *(épique E1)* ; la révocation d'un jeton d'accès individuel reste impossible ; désignation formelle et référentiel TRACFIN en cours *(voir note)* |
| 2 — Classification des risques et procédures écrites | Partiellement réalisé — infrastructure livrée, version `2026-08-v1` en vigueur ; **aucun point d'entrée ne permet d'attribuer un niveau de risque** et aucun verrou ne subordonne une attribution à l'adoption du document ; révision `2026-08-v2` rédigée le 18 août 2026 et non mise en vigueur ; divergence sur la date d'adoption à arbitrer *(sections 7.3 et note ci-dessous)* |
| 3 — Entrée en relation et vérification de l'association | Partiellement réalisé — vérifications à l'entrée livrées, tant pour les associations dépourvues de numéro SIREN que, depuis le 18 août 2026, pour celles dont le numéro RNA n'est pas connu, avec un périmètre loi 1901 couvrant la famille INSEE `92` ; deux écarts de conception sur la voie d'entrée par numéro SIREN *(section 7.2)* ; surveillance périodique à compléter |
| 4 — Gel des avoirs | Partiellement réalisé — contrôles à l'adhésion et au don, journal d'audit, registre, alertes (correspondance et criblage impossible), traitement opérateur et éléments de décision livrés ; re-filtrage périodique automatique, formalisation de la procédure DG Trésor et purge à cinq ans à livrer. Une partie des alertes déjà émises reste dépourvue de preuve *(voir points ouverts, épique E4)* |
| 5 — Surveillance des opérations atypiques et déclaration | Non réalisé — planifié |
| 6 — Conservation des documents et rapport annuel | Non réalisé — planifié |

> **Note sur la responsabilité 6.** Cette responsabilité reste non engagée sur ses livrables propres — archivage immuable, purge à cinq ans, rapport annuel. L'un de ses travaux restants a toutefois changé d'état : la revue de sécurité du dispositif a été conduite le 20 août 2026 et consignée. Elle n'a pas conclu sans réserve ; ses conclusions et les risques qu'elle accepte explicitement sont repris en section 7.2.
>
> **Note sur les responsabilités 1 et 2.** Plusieurs fiches indiquent encore « Planifié » pour ces deux responsabilités : leur tableau de statut reflète l'état connu à la date de leur rédaction et n'a pas été reconsidéré depuis. Les fiches de référence de ces responsabilités — E1 (6 août) pour la responsabilité 1, E2 (7 août) pour la responsabilité 2 — décrivent respectivement le cloisonnement technique du rôle et l'infrastructure de classification des risques comme livrés. La présente synthèse retient l'état décrit dans la fiche de référence de chaque responsabilité.

---

## 5. Les contrôles mis en place — tableau de synthèse

Les tableaux suivants couvrent l'intégralité du parcours, des contrôles pré-existants à ceux ajoutés depuis. Trois familles de contrôles sont distinguées : ceux qui existaient avant le Sprint 19, ceux que ce sprint a ajoutés au titre du dispositif LCB-FT, et ceux ajoutés depuis sans relever de ce dispositif. Cette dernière famille est recensée parce qu'elle modifie le parcours de publication et de don qu'un lecteur des deux premiers tableaux supposerait inchangé — non parce qu'elle satisfait une obligation LCB-FT.

### 5.1 Contrôles pré-existants (antérieurs au Sprint 19)

| Contrôle | Déclencheur | Déclenchement | Effet sur le parcours | Déblocage |
|---|---|---|---|---|
| Confirmation d'adresse email | Tout nouvel utilisateur à l'inscription | Automatique | Bloquant — compte inutilisable sans confirmation | Lien envoyé par email |
| Modération du dossier d'identification | Opérateur (curateur) | Geste humain | Bloquant — aucune campagne possible sans dossier validé | Curateur (validation ou rejet motivé) |
| Objectif de campagne strictement positif | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée | Association (corriger l'objectif) |
| Vérification KYB avant publication | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée si statut KYB non vérifié | Curateur (compléter la procédure de vérification) |
| Compte Mollie connecté avant publication | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée sans compte de paiement connecté, ou, pour une association rattachée à HelloAsso, sans liaison active (motif journalisé `BANK_NOT_CONNECTED` ; `BANK_CONNECTION_BROKEN` pour une liaison rompue) | Association (se connecter à Mollie) — *pour une association rattachée à HelloAsso (défaut depuis le 2 novembre 2026) : coller sa clé d'API HelloAsso et accepter le mandat ; seul le curateur peut lui attribuer Mollie, à sa demande* |
| KYC Mollie complète avant publication | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée si KYC Mollie incomplète. *Apprécié sur l'état enregistré par la plateforme, qui n'est plus réactualisé une fois le compte validé et autorisé à encaisser : une perte de validation ultérieure chez Mollie n'est pas détectée (section 7.2, responsabilité n° 3). Pour une association rattachée à HelloAsso (depuis le 2 novembre 2026), publication refusée tant que HelloAsso ne déclare pas l'organisation éligible à l'encaissement ; cette éligibilité est relue une fois par jour lorsqu'elle est acquise* | Association (finaliser l'onboarding Mollie, ou son dossier HelloAsso) |

### 5.2 Contrôles ajoutés dans ce sprint (LCB-FT)

| Contrôle | Déclencheur | Déclenchement | Effet sur le parcours | Déblocage |
|---|---|---|---|---|
| Vérification dans les registres publics (E3) | Curateur lors de l'instruction du dossier | Geste humain | Non bloquant en lui-même — alimente le dossier ; requis pour que le filtrage gel soit complet à l'entrée en relation, et fonde le verdict de périmètre qui, lui, est bloquant | Curateur (relancer la consultation) |
| Vérification du périmètre loi de 1901 (E3) | Système, à partir de la catégorie juridique INSEE captée lors du scan des registres | Automatique sur événement | **Bloquant** — une entité établie hors du périmètre de la loi de 1901 ne peut pas être approuvée · un périmètre indéterminé n'est pas bloquant | Curateur (relancer la consultation des registres ; le verdict lui-même n'est pas contournable) |
| Identification des bénéficiaires effectifs (E3) | Curateur lors de l'instruction du dossier | Geste humain | Non bloquant en lui-même — l'absence de bénéficiaire effectif au sens strict ne bloque pas l'approbation ; chaque bénéficiaire retenu est en revanche filtré contre le registre de gel, et une correspondance bloque | Curateur (renseigner les bénéficiaires effectifs) |
| Saisie des représentants légaux (E4) | Curateur lors de l'instruction du dossier, d'après les pièces d'identification | Geste humain | **Bloquant** — l'approbation exige au moins un représentant légal retenu au dossier · évite le blocage sans recours des associations dont les dirigeants ne sont pas publiés au Journal officiel | Curateur (renseigner les représentants légaux) |
| Filtrage gel des avoirs — entrée en relation (E4) | Système, déclenché par la validation du dossier par le curateur | Automatique sur événement · sans possibilité de contournement opérateur | Bloquant — la validation est refusée en cas de correspondance ou d'impossibilité de contrôle · l'association ne reçoit qu'un refus générique | Responsable de la conformité (examen de l'alerte) |
| Mise à jour automatique du registre de gel (E4) | Planificateur interne (cron) | Automatique · périodique | Non bloquant — en cas d'indisponibilité, le dernier registre connu est conservé | Automatique à la prochaine exécution réussie |
| Filtrage gel des avoirs — création d'un don (E4) | Système, déclenché avant tout encaissement | Automatique sur événement · sans possibilité de contournement | Bloquant — aucun paiement initié en cas de correspondance ou d'impossibilité de contrôle, sauf correspondances toutes jugées faux positif par le responsable de la conformité pour ce profil donateur (levée journalisée, suspendue tant qu'une alerte de gel du donateur est ouverte — correctif du 16 novembre 2026, applicable à compter de son déploiement) · le donateur ne reçoit qu'un refus générique | Responsable de la conformité (examen de l'alerte) |
| Alerte de criblage impossible (E4) | Système, lorsqu'un contrôle de gel obligatoire n'a pas pu être effectué (registre non chargé, dirigeants absents du dossier, incident technique) | Automatique sur événement | Non bloquant en lui-même — le blocage est déjà produit par l'issue du criblage · gravité moyenne, distincte de la correspondance signalée | Responsable de la conformité (examen de l'alerte) |
| Traitement d'une alerte de gel (E4) | Responsable de la conformité | Geste humain | Non bloquant sur le parcours en cours — traitement postérieur à la détection · les éléments de preuve du rapprochement sont présentés à l'appui de la décision | Responsable de la conformité |
| Information à la Direction générale du Trésor (E4) | Responsable de la conformité, lors de la clôture d'une alerte avec décision « correspondance avérée » | Automatiquement exigé à la clôture | Bloquant sur la clôture de l'alerte — impossible de clore sans renseigner la date, le moyen et la référence de l'information | Responsable de la conformité (renseigner les champs obligatoires) |
| Notification de la fonction conformité sur alerte de gel au don (E4) | Système, à la création de l'alerte | Automatique sur événement · une seule fois par alerte ouverte | Non bloquant — le refus du don est déjà produit par le criblage · envoi au mieux, sans preuve de délivrance ni relance · limité aux alertes de gel portant sur un donateur | Sans objet — l'alerte reste accessible dans l'espace de traitement même si le courriel échoue |

### 5.3 Contrôles ajoutés depuis, hors dispositif LCB-FT

Ces contrôles ne satisfont aucune obligation LCB-FT et ne sont rattachés à aucune des six responsabilités. Ils sont recensés ici parce qu'ils modifient le parcours de publication d'une campagne et celui du don, qu'un lecteur des deux tableaux précédents supposerait inchangé.

| Contrôle | Déclencheur | Déclenchement | Effet sur le parcours | Déblocage |
|---|---|---|---|---|
| Budget prévisionnel équilibré *(bloquant depuis le 17 août 2026 ; auparavant recommandation)* | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée si les deux volets ne sont pas renseignés ou si leur écart atteint un euro | Association (équilibrer le budget) |
| Résultat attendu renseigné *(bloquant depuis le 17 août 2026 ; auparavant recommandation)* | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée en deçà de vingt caractères | Association (renseigner le résultat attendu) |
| Calendrier de collecte renseigné *(bloquant depuis le 26 août 2026 ; auparavant non vérifié côté serveur malgré un blocage déjà affiché côté interface)* | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication refusée si la date de début ou de fin n'est pas renseignée | Association (renseigner les deux dates) |
| Plafond de collecte d'une campagne | Système, avant toute initiation de paiement | Automatique sur événement | Bloquant — le don est refusé lorsqu'il porterait la collecte au-delà de l'objectif majoré d'une marge paramétrable. Le plafond tient compte des montants réservés par les paiements encore ouverts, de sorte que deux paiements simultanés ne puissent pas dépasser ensemble le plafond | Sans objet — le donateur peut donner un montant compatible avec la capacité restante |
| Nombre de paiements simultanément ouverts sur une campagne | Système, avant toute initiation de paiement | Automatique sur événement | Bloquant au-delà du seuil configuré — empêche qu'un tiers non authentifié immobilise la capacité restante d'une campagne en ouvrant des paiements qu'il n'honore pas *(constat d'audit du 20 août 2026)* | Automatique à l'expiration des réservations |
| Vérification du format et du titulaire d'un IBAN de bénéficiaire de paiement *(ajouté le 6 septembre 2026)* | Association, à l'ajout d'un IBAN puis au déclenchement de la vérification VOP | Automatique sur événement (format) · geste humain (déclenchement VOP) | Bloquant pour la sélection en paiement — seul un IBAN au statut vérifié et actif apparaît dans le formulaire ; **non opérant en production tant que le jeton d'API n'est pas remplacé**, et **en local comme en staging le statut vérifié résulte d'une simulation** et non d'une vérification bancaire : voir `verification-payee-iban.md` points 4.1, 4.3 et 4.4 (hors dispositif LCB-FT) | Association (corriger l'IBAN ou relancer la vérification) |
| Autorisation bancaire du décaissement par l'association *(ajouté le 8 septembre 2026)* | Association, à la confirmation d'un décaissement | Geste humain — authentification forte auprès de sa propre banque | Bloquant de fait lorsque l'exécution réelle est activée — le virement est alors initié via Bridge en Open Banking : l'association est le débiteur et aucun mouvement de fonds n'a lieu sans son authentification bancaire. **En production, l'exécution réelle n'est pas encore activée** : les identifiants Bridge de production ne sont pas provisionnés, `app.bridge.demo-mode` vaut `true` par défaut (`BRIDGE_DEMO_MODE`) et le décaissement est alors **simulé** — aucun appel à Bridge, aucune authentification bancaire, aucun mouvement de fonds, et le règlement est marqué acquis sans confirmation d'une banque. Le contrôle décrit ici ne vaut donc qu'une fois `BRIDGE_DEMO_MODE=false` et les identifiants posés sur l'environnement de production. Tant que ce n'est pas le cas, l'interface de production désactive le bouton d'émission d'un paiement et affiche « Les paiements ne sont pas encore activés » : aucune association ne peut déclencher un décaissement simulé depuis l'application. La condition est calculée par le serveur (`paymentsEnabled`) et combine le mode démo et le profil d'exécution — seule la production est fermée, les environnements locaux et de pré-production conservent le parcours simulé. Le contrôle n'est pas seulement d'interface : le serveur refuse (409) la création comme la confirmation d'un décaissement dans la même condition, de sorte qu'une requête rejouée directement sur l'API échoue au lieu d'être simulée. Les fonds vont directement de son compte vers l'IBAN du bénéficiaire ; ni Bridge ni CommonLink ne détiennent les fonds. L'attestation on-chain n'est publiée qu'après règlement effectif constaté par la banque. *(complété le 23 septembre 2026)* Deux issues sont distinguées : un **refus bancaire** est terminal et le lien d'autorisation est alors révoqué auprès de Bridge avant que le montant ne soit rendu au solde de la campagne, car Bridge laisse utilisable un lien refusé ; un **abandon** — lien expiré ou révoqué sans autorisation — n'est pas un échec, aucun mouvement n'ayant pu avoir lieu : le décaissement redevient réémettable ; son montant redevient émettable mais reste réservé sur le solde disponible de la campagne tant que l'association ne l'a ni réémis ni annulé. *(précisé le 21 octobre 2026)* L'association peut **annuler** un décaissement qu'aucun virement n'engage — jamais émis, ou abandonné — ce qui le clôt définitivement et rend son montant au solde disponible ; l'annulation est refusée dès qu'un virement est en cours d'autorisation ou d'exécution, un lien d'autorisation existant est révoqué auprès de Bridge avant l'annulation, et elle reste possible lorsque l'exécution réelle est désactivée, puisqu'elle ne déplace aucun fonds (voir `E7-decaissements-bridge-cycle-de-vie.md`, point 4.5). La durée de vie du lien est configurable par environnement (`app.bridge.link-validity`, un jour par défaut) et borne la durée pendant laquelle un montant reste engagé sans autorisation (hors dispositif LCB-FT) | Association (autoriser ou abandonner le virement auprès de sa banque ; un abandon est sans conséquence et le décaissement peut être réémis ou annulé) |
| Mandat de prélèvement SEPA en vigueur *(ajouté le 6 décembre 2026, non encore déployé)* | Association lors de la demande de publication | Automatique sur événement | Bloquant — publication d'une campagne en brouillon refusée sans mandat de prélèvement signé et non caduc (36 mois sans prélèvement), refus journalisé (motif `DIRECT_DEBIT_MANDATE_MISSING`) ; la remise en ligne après une pause et une transition faite par l'administration n'y repassent pas, comme pour les autres conditions de publication. Non encore déployé (16 décembre 2026) : l'espace d'administration ne met plus en ligne qu'une campagne en pause : une campagne en brouillon n'est publiée que par son association, avec toutes les conditions de publication (fiche E3, point 4), et ces deux chemins refusent une remise en ligne tant que la collecte est suspendue (révocation du mandat ou impayé), refus non journalisé ; un mandat caduc ne les bloque pas. Non encore déployé (16 décembre 2026) : pendant une suspension pour impayé décidée par un curateur, publication refusée quel que soit le mandat (motif `BILLING_SUSPENDED`) et dons refusés (`facturation-commission.md`, point 9 bis) | Association (signer le mandat de prélèvement chez Qonto) |
| Collecte suspendue après la révocation du mandat de prélèvement *(ajouté le 6 décembre 2026, non encore déployé)* | Système, avant toute initiation de paiement | Automatique sur événement | Bloquant — après une révocation et tant qu'aucun nouveau mandat n'est signé, le don est refusé et le formulaire de don désactivé (grisé) ; un mandat caduc ne suspend jamais une collecte | Automatique à la signature d'un nouveau mandat |

Les trois premières conditions traduisent une exigence de sincérité de la sollicitation : un donateur est sollicité au regard d'un plan chiffré, d'un résultat annoncé et d'une période de collecte définie — trois des cinq éléments que la notice ACPR de collecte ouverte au public impose de porter à la connaissance du donateur (voir `notice-collecte-publique-mentions-obligatoires.md`, hors dispositif LCB-FT, pour le détail des cinq éléments et de leur affichage sur la page publique). Le budget et le résultat attendu étaient présentés à l'association comme des recommandations et sont devenus bloquants le 17 août 2026 ; le calendrier l'est devenu le 26 août 2026, jusqu'alors bloquant côté interface mais non vérifié côté serveur. Les trois conditions sont appliquées dans l'interface et, indépendamment, par le serveur, avec des règles identiques de part et d'autre. **Elles s'ajoutent au verrou de vérification du dossier d'identification et ne s'y substituent pas.**

Le plafond de collecte répond à une contrainte d'irréversibilité et non à une logique de vigilance : une fois un paiement encaissé, le reçu fiscal est numéroté, son empreinte inscrite sur la chaîne et le document transmis au donateur, de sorte qu'un remboursement n'est pas une opération ordinaire. Le refus intervient au seul moment où il est encore sans conséquence. **Ce contrôle ne constitue en rien un dispositif de détection d'opérations atypiques** — il ne mesure ni la récurrence, ni le fractionnement, ni la cohérence d'un versement ; la responsabilité n° 5 reste entière.

---

## 6. Fiches de contrôle détaillées

Ce document s'appuie sur les seize fiches individuelles suivantes, disponibles dans le répertoire `docs/legal/` :

| Épique | Fiche | Objet | Lien de suivi |
|---|---|---|---|
| E1 | E1-role-responsable-conformite.md | Cloisonnement du rôle de responsable de la conformité | [1216210976716059](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716059) |
| E1 | E1-referentiel-declarant-tracfin.md | Référentiel de déclaration TRACFIN | [1216210976716058](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716058) |
| E2 | E2-niveau-de-risque-donnees.md | Enregistrement du niveau de risque | [1216210976716065](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716065) |
| E2 | E2-correspondance-risque-vigilance.md | Mesures de vigilance différenciées par niveau de risque | [1216210976716064](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716064) |
| E3 | E3-controle-registres-publics.md | Consultation des registres officiels (RNA / Infogreffe) | [1216210976716067](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716067) |
| E3 | E3-controle-perimetre-loi-1901.md | Vérification du périmètre de la loi de 1901 | [1216210976716070](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716070) |
| E3 | E3-identification-beneficiaires-effectifs.md | Identification des bénéficiaires effectifs | [1216210976716068](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716068) |
| E3 | E3-non-delegation-diligences-prestataire.md | Non-délégation des diligences LCB-FT à un tiers | [1216210976716072](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716072) |
| E3 | E3-verrou-verification-avant-collecte.md | Verrou de vérification avant ouverture de collecte | [1216210976716069](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716069) |
| E4 | E4-service-controle-mesures-de-gel.md | Service de filtrage des avoirs gelés | [1216210853624504](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624504) |
| E4 | E4-journal-controles-de-gel.md | Journal immuable des contrôles (chaîne de hachage) | [1216210853624508](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624508) |
| E4 | E4-mise-a-jour-registre-de-gel.md | Mise à jour automatique du registre national | [1216210853624507](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624507) |
| E4 | E4-controle-gel-entree-en-relation.md | Filtrage à l'entrée en relation d'affaires, y compris la constitution du périmètre des personnes physiques filtrées | [1216210853624505](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624505) |
| E4 | E4-controle-gel-des-dons.md | Filtrage à la création d'un don | [1216210853624506](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624506) |
| E4 | E4-traitement-alerte-et-information-tresor.md | Traitement des alertes et notification DG Trésor | [1216210853624509](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624509) |
| E4 | E4-preuve-de-correspondance-gel.md | Éléments de décision du responsable de la conformité sur une alerte de correspondance | *(non renseigné)* |

Les liens de suivi renvoient au référentiel interne de gestion de projet (Asana), où chaque livrable est suivi individuellement. Ils sont reproduits depuis l'en-tête des fiches. La fiche *Preuve de correspondance* fait exception : elle n'est rattachée à aucun élément de suivi, le référentiel de projet ne comportant aucune tâche correspondant à ce livrable, dont la réalisation procède d'un constat fait à la mise en service et non d'une tâche planifiée.

Chaque fiche porte en outre, à la fin de sa section « ce que ce contrôle ne couvre pas », un tableau **« Suivi des travaux restants »** rattachant chacun de ses points ouverts à la tâche correspondante du référentiel de projet, ou signalant explicitement l'absence d'une telle tâche. La section 7 ci-après en donne la vue consolidée.

**Une fiche du répertoire ne relève pas du dispositif LCB-FT.** Le répertoire `docs/legal/` comporte en outre une fiche consacrée à la rédaction du reçu fiscal et à la mention du mode de versement (`E5-recu-fiscal-mentions.md`, 17 août 2026). Elle porte sur le reçu prévu à l'article 200 du code général des impôts (le seul que la plateforme émet, au profit de donateurs particuliers), et, depuis le 10 novembre 2026, sur le contrôle du montant payé qui conditionne son émission (section 9), et, depuis le 23 novembre 2026, sur la signature apposée sur les reçus et l'attestation du signataire journalisée (section 10) ainsi que sur l'arbitrage de la direction : rédaction du reçu, éléments sans lesquels la collecte d'une association est suspendue, durée de conservation (section 11) ; elle ne se rattache à aucune des six responsabilités du dispositif interne. Elle n'entre donc pas dans le décompte des seize fiches ci-dessus et aucune conclusion sur le dispositif LCB-FT ne peut en être tirée. Son nom de fichier porte le préfixe `E5-`, qui désigne par ailleurs l'épique « Surveillance des opérations atypiques » : ce préfixe ne doit pas être lu comme un rattachement à cette épique.

**Une seconde fiche, hors dispositif LCB-FT, a été ajoutée le 26 août 2026 : `notice-collecte-publique-mentions-obligatoires.md`.** Elle porte sur les cinq éléments que la notice ACPR impose de décrire sur la page publique d'une campagne en collecte ouverte au public (objet, montant cible, calendrier, description chiffrée de l'utilisation des fonds, résultat attendu) — deux d'entre eux, le montant cible et le calendrier, n'atteignaient pas la page publique avant cette date. Comme pour la fiche précédente, aucune conclusion sur le dispositif LCB-FT ne peut en être tirée. Son nom de fichier ne porte volontairement aucun préfixe `E`, pour ne pas reproduire la confusion relevée ci-dessus sur `E5-recu-fiscal-mentions.md`.

**Une quatrième fiche, hors dispositif LCB-FT, a été ajoutée le 28 septembre 2026 : `E7-decaissements-bridge-cycle-de-vie.md`.** Elle détaille le fonctionnement du mécanisme résumé à la ligne « Autorisation bancaire du décaissement par l'association » de la section 5.3 ci-dessus : à quel moment le montant d'un virement cesse d'être allouable à une campagne, à quel moment il est réellement débité, ce qui le rend de nouveau disponible, et les trois familles d'issue d'un virement refusé avec la conduite que chacune appelle. Elle est rédigée pour un lecteur non technique. Comme pour les fiches précédentes, aucune conclusion sur le dispositif LCB-FT ne peut en être tirée. Son nom de fichier porte le préfixe `E7-` ; ce préfixe ne désigne aucune des quatre épiques du dispositif LCB-FT (E1 à E4) et ne doit pas être lu comme un rattachement à ce dispositif. Elle déclare trois points ouverts, dont l'absence de détection d'un virement figé chez une banque qui ne rapporte pas son exécution, et rappelle que **l'exécution réelle des virements n'est pas activée en production**.

La troisième fiche hors dispositif est `verification-payee-iban.md` (6 septembre 2026), déjà recensée en section 5.3.

**Une cinquième fiche, hors dispositif LCB-FT, a été ajoutée le 29 septembre 2026 :
`registre-onchain-des-depenses.md`.** Elle documente l'état réel de l'inscription au registre
public on-chain : les dons y sont réellement inscrits (`recordDonation` câblé au contrat), les
dépenses ne le sont pas (`OnchainRegistryClient.recordPayout` est un stub qui lève
`NotImplementedError` ; chaque décaissement confirmé produit un job `RECORD_PAYOUT` qui échoue et
s'accumule à l'état `FAILED`). Cette fiche est produite parce que le sprint 2 du dashboard donateur
introduit le premier écran s'adressant au donateur qui mentionne ce registre. Comme pour les fiches
précédentes, aucune conclusion sur le dispositif LCB-FT ne peut en être tirée. Son nom de fichier ne
porte volontairement aucun préfixe `E`, pour la même raison que les fiches précédentes.

**Une sixième fiche, hors dispositif LCB-FT, a été ajoutée le 12 octobre 2026 :
`suivi-statut-prestataire-paiement.md`.** Elle décrit la manière dont la plateforme se tient
informée de l'avancement du dossier de l'association chez le prestataire de paiement, ce qui
détermine le moment où la seconde condition du verrou cumulatif décrit par la fiche
*E3 — Non-délégation* est tenue pour remplie. Elle n'est pas comptée parmi les seize fiches du
dispositif : la vérification qu'elle suit est conduite par le prestataire pour son propre compte,
et la présenter comme un contrôle LCB-FT de CommonLink contredirait la conclusion de la fiche
*Non-délégation*. Elle déclare un écart ouvert — la perte de validation d'un compte qui encaisse
déjà n'est pas détectée — repris en section 7.2. Aucune conclusion sur le dispositif LCB-FT ne peut
en être tirée. Son nom de fichier ne porte volontairement aucun préfixe `E`.

**Une septième fiche, hors dispositif LCB-FT, a été ajoutée le 10 novembre 2026 :
`mise-a-disposition-fonds-helloasso.md`.** Elle décrit comment la plateforme sait si l'argent d'un
don payé via HelloAsso est arrivé sur le compte bancaire de l'association (suivi quotidien de chaque
don, délai de sécurité de deux jours ouvrés après le virement de HelloAsso), et pourquoi seuls ces
dons peuvent financer un paiement fournisseur, comme le précise la fiche *E7* (points 4.1 et 4.2).
Elle décrit aussi le retrait des dons remboursés et les alertes à l'équipe technique, et, depuis le
11 novembre 2026, la confirmation de réception d'un versement par l'association (après relecture
chez HelloAsso), le déblocage manuel par un curateur sur la ligne du relevé bancaire, et le montant
des dons pas encore versés affiché avant une déconnexion — tous trois journalisés au journal de
conformité ; la confirmation et l'avertissement sont proposés à l'écran de l'association, le
déblocage n'a pas d'écran. Elle déclare ce qui n'est pas encore en place (validation des textes en
brouillon, durée de conservation du justificatif de déblocage, statut « remboursé » et
annulation du reçu fiscal). Elle n'est pas
comptée parmi les seize fiches du dispositif. Aucune conclusion sur le dispositif LCB-FT ne peut en
être tirée. Son nom de fichier ne porte volontairement aucun préfixe `E`.

**Une huitième fiche, hors dispositif LCB-FT, a été ajoutée le 16 novembre 2026 :
`acceptation-cgu-versionnees.md`.** Elle décrit l'acceptation des conditions générales définitives
et, depuis le 24 novembre 2026, de la politique de confidentialité, trois textes
repris mot pour mot du site vitrine : une nouvelle version à chaque modification du texte, en
vigueur dès la mise en production, l'historique conservé en base ; le donateur accepte les CGU
donateurs et la politique de confidentialité à chaque don, l'association accepte les conditions
qui lui sont destinées et la politique de confidentialité, dans leur
version en vigueur, à sa connexion et, contrôle vérifié par le serveur, à la publication d'une
campagne ; la preuve enregistre la version réellement affichée. Elle déclare ce qui reste ouvert
(blocage limité à la publication, pas d'information préalable par courrier électronique). Elle n'est pas
comptée parmi les seize fiches du dispositif. Aucune conclusion sur le dispositif LCB-FT ne peut en
être tirée.

**Une neuvième fiche, hors dispositif LCB-FT, a été ajoutée le 6 décembre 2026 :
`mandat-prelevement-sepa.md`.** Elle décrit le mandat de prélèvement SEPA par lequel l'association
autorise CommonLink à prélever ses factures : signature sur la page de Qonto, trace de la demande
conservée avant tout appel, réponses de Qonto gardées telles quelles, notifications vérifiées puis
relues, PDF et copie par courrier électronique, verrous de publication et de collecte (section 5.3),
caducité, changement de compte, révocation et conservation. Elle déclare ce qui reste ouvert, notamment :
de la facturation, à la date de cette mention seuls le calcul mensuel, l'émission, l'envoi et le prélèvement des factures étaient livrés, non encore déployés : ni nouvelle présentation d'un prélèvement rejeté, ni suivi des virements, ni suspension pour impayé (livrés depuis, non déployés : voir le complément du 16 décembre 2026 ci-après), tout échec se traitant à la main, et aucun débit bancaire réel n'a encore été observé *(complément du 8 décembre 2026, non encore déployé : chaque 1er du mois, une facture interne pour chaque association ayant des dons encaissés, une au plus par mois, 8 % HT des dons encaissés du mois précédent (et, depuis le 9 décembre 2026, sur une ligne à part, des dons encore non facturés du mois qui précède le mois facturé, encaissés après la facture de leur mois ou d'un mois resté sans facture ; un don non facturé plus ancien n'est jamais facturé automatiquement et déclenche une alerte) et TVA de 20 % ; complément du 9 décembre 2026, non encore déployé : chaque facture calculée est émise chez Qonto, qui la numérote, son total contrôlé contre celui de CommonLink (écart : facture bloquée), puis envoyée à l'association par le réseau de la facture électronique quand elle y est joignable (jamais éprouvé avant la production) ou en PDF par e-mail ; l'e-mail de CommonLink vaut notification préalable du prélèvement, ou demande un virement en l'absence de mandat signé ; cet e-mail peut partir après la date d'émission (PDF ou réponse de Qonto en retard, envoi en échec) : s'il part moins de 10 jours avant l'échéance de la facture, ou après elle, la date du prélèvement ou la date limite du virement qu'il annonce est reportée au 15 suivant qui laisse 10 jours, sans pénalité, la facture gardant son échéance imprimée ; la date annoncée est enregistrée ; un e-mail envoyé n'est jamais corrigé, ni après un changement de compte ni après une révocation du mandat ; complément du 10 décembre 2026, non encore déployé : chaque facture dont l'e-mail annonce un prélèvement est prélevée une fois chez Qonto, à la date annoncée, après relecture du mandat et de la facture ; un rappel par e-mail part 5 jours avant ; le résultat est relu chez Qonto et la facture passe réglée ou en échec ; une facture qui ne peut pas être prélevée (mandat révoqué ou remplacé après l'e-mail, date de création dépassée), un rejet ou un remboursement déclenche une alerte et se traite à la main, jamais par une nouvelle présentation ; ni suivi des virements, ni suspension pour impayé ; complément du 16 décembre 2026 : ce calcul, cette émission, cet envoi et ce prélèvement sont en production, chaque échec s'y traitant encore à la main ; livrés sur la branche de la facturation partie 2, non encore déployés : nouvelle présentation après un rejet ou un remboursement, report au 15 suivant, virement demandé ensuite, suivi des virements reçus, contestation d'une facture par un curateur (conservée après sa levée depuis le 17 décembre 2026), effets d'une révocation sur les factures et reprise sur un nouveau mandat, écran Facturation de l'association, puis (16 et 17 décembre 2026) suspension pour impayé décidée par un curateur avec un motif et la date du préavis envoyé à la main, refusée moins de 15 jours après cette date, aux effets d'une révocation (dons et publication refusés), annoncée à l'association par e-mail ainsi que sa levée, levée à la main ou automatiquement quand plus rien n'est dû (ni facture à régler par virement, ni facture reprise sur un nouveau mandat et pas encore réglée), chaque suspension et chaque levée écrite au journal de conformité ; détail dans la fiche `facturation-commission.md`)*, et aucune
suppression n'intervient à l'échéance de conservation. *(Complément du 7 décembre 2026, non encore déployé : l'IBAN du mandat et les réponses de Qonto sont désormais chiffrés en base, avec la clé des données de conformité ; en préproduction, seulement si cette clé est définie. Un mandat signé annulé directement chez Qonto ou auprès de la banque est désormais détecté par une relecture quotidienne des mandats signés (délai réglable) : il est révoqué et la collecte suspendue, au plus un jour après l'annulation par défaut ; rien n'est relu en mode démonstration.)* Non encore déployée à cette date. Elle n'est pas comptée parmi les seize fiches
du dispositif. Aucune conclusion sur le dispositif LCB-FT ne peut en être tirée.

**Une dixième fiche, hors dispositif LCB-FT, a été ajoutée le 16 décembre 2026 :
`facturation-commission.md`.** Elle décrit la facturation de la commission de CommonLink aux associations, d'après le code : calcul mensuel (8 % HT des dons encaissés, TVA de 20 %, arrondis sur chaque ligne, ligne de retard), facture émise et numérotée chez Qonto, e-mail de facture valant notification préalable, rappel 5 jours avant, prélèvement SEPA à la date annoncée et suivi de son résultat, en production ; et, livrés mais non encore déployés, la nouvelle présentation, le report au 15 et le règlement par virement après un échec, la nouvelle présentation non comptée quand la cause ne vient pas de l'association, le suivi des virements, la contestation par un curateur et son historique, la suspension pour impayé décidée par un curateur et l'écran Facturation de l'association ; ainsi que les alertes copiées à l'équipe finances et la conservation. Elle déclare ce qui reste ouvert, notamment : facture électronique jamais éprouvée, aucun prélèvement réel encore présenté, dons remboursés non déduits, préavis de suspension envoyé à la main et daté sur déclaration du curateur, délais de réponse à une contestation affichés mais non contrôlés, aucune suppression à l'échéance de conservation. Elle n'est pas comptée parmi les seize fiches du dispositif. Aucune conclusion sur le dispositif LCB-FT ne peut en être tirée.

La saisie des représentants légaux comme bénéficiaires effectifs faisait initialement l'objet d'une fiche séparée, rédigée dans un registre technique. Elle est intégrée à la fiche *Filtrage à l'entrée en relation d'affaires*, dont elle constitue le périmètre d'application : le contrôle de gel porte sur les personnes physiques identifiées au dossier, et les conditions de leur identification ne se lisent pas utilement séparément du contrôle qu'elles alimentent.

---

## 7. Ce qui reste à faire — vue consolidée et suivi

Cette section rassemble, par nature de travail, l'ensemble des points ouverts déclarés par les seize fiches, avec la référence de suivi correspondante. Elle ne crée aucune information nouvelle : elle consolide ce que chaque fiche énonce dans sa propre section « ce que ce contrôle ne couvre pas ».

Trois natures de travail sont distinguées, car elles n'appellent ni les mêmes acteurs ni les mêmes délais : les **prérequis non techniques**, à la charge de l'entité ; les **développements restants**, à la charge de l'équipe technique ; les **arbitrages** relevant de la commission juridique, qui ne sont pas des tâches et n'ont pas de référence de suivi.

### 7.1 Prérequis non techniques — bloquants pour certains développements

| Prérequis | Ce qu'il bloque | Lien de suivi |
|---|---|---|
| Désigner le responsable LCB-FT, le déclarant et le correspondant TRACFIN | Utilisation effective de l'espace de conformité ; obligation de notification à la DG Trésor | [1216210976716057](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716057) |
| Compte ERMES actif et numéro de télédéclarant | Toute déclaration de soupçon ; modèle de dossier de soupçon | [1216210976716058](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716058) |
| Classification des risques rédigée, datée et validée par l'organe compétent | Attribution d'un niveau de risque autre que « standard » ; niveau de diligence exigible sur les pièces d'identité | [1216210976716062](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716062) |
| Procédures LCB-FT écrites | Conduite à tenir en cas de correspondance ; procédure de notification DG Trésor ; back-office de revue | [1216210976716063](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716063) |
| Documentation de l'interdiction de divulgation et du devoir d'abstention | Modèle de dossier de soupçon | [1216210853624515](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624515) |
| Formation de l'équipe à la LCB-FT | Aucun développement — condition d'exploitation | [1216210976716055](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716055) |
| Seuils de fractionnement validés | Détection du fractionnement | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Boîte de la fonction conformité effectivement surveillée, et son filtrage anti-indésirable configuré pour ne pas écarter les notifications de la plateforme | Efficacité réelle de la notification des alertes de gel au don — le mécanisme technique est livré, sa portée dépend entièrement de la surveillance de la boîte destinataire | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Délai cible de traitement d'une alerte de gel | Relance et escalade sur alerte non traitée — rien ne peut être développé avant que le délai ne soit fixé | *Aucune tâche de suivi identifiée dans le référentiel de projet* |

**Un prérequis est devenu sans objet.** Le contrat de tierce introduction au titre de l'article R. 561-13 du code monétaire et financier n'est plus requis : la **décision interne D11 du 7 août 2026** a acté qu'aucune tierce introduction n'est pratiquée. La tâche correspondante — [1216210976716071](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716071) — est à **clore** et ne bloque plus rien. La fiche *E3 — Non-délégation des diligences au prestataire de paiement* corrobore cette décision pour le prestataire de paiement effectivement utilisé, en établissant qu'aucune information de vérification ne transite de ce prestataire vers CommonLink ; elle ne se prononce pas sur les autres canaux.

### 7.2 Développements restants par responsabilité

**Responsabilité n° 1 — Désignation et cloisonnement des accès**

| Travail restant | Lien de suivi |
|---|---|
| Cloisonnement des dossiers de soupçon par déclarant — un déclarant ne visualise que ses propres dossiers | [1216210976716060](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716060) |
| Interface de gestion des désignations de déclarants | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Révocation d'un jeton d'accès individuel — l'exclusion immédiate d'un compte de conformité compromis suppose aujourd'hui une rotation du secret de signature, qui invalide toutes les sessions *(constat d'audit du 20 août 2026, non corrigé)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |

**Responsabilité n° 2 — Classification des risques**

L'infrastructure est livrée. Le seul travail restant est le prérequis non technique de la section 7.1. La collecte et la vérification automatiques des pièces exigées par niveau de risque ne sont rattachées à aucune tâche de suivi.

**Responsabilité n° 3 — Entrée en relation et vérification de l'association**

| Travail restant | Lien de suivi |
|---|---|
| Traçage des refus d'ouverture de collecte et métriques du rapport annuel | [1217152626184665](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1217152626184665) |
| Reconsultation périodique programmée des registres publics — détection d'un changement de dirigeant, d'une dissolution ou d'une radiation | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Collecte d'une pièce d'identité propre à chaque bénéficiaire effectif | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Contrainte d'unicité du numéro SIREN au niveau du schéma de base de données — l'unicité n'est aujourd'hui assurée que par le logiciel, sur la seule voie de création de compte | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Statut d'activité des associations identifiées par leur seul numéro SIREN sans numéro RNA connu — la consultation du Journal officiel, qui s'effectue sur le numéro RNA, n'a pas lieu pour elles *(depuis le 26 novembre 2026, refermé lorsque le registre associe un numéro RNA au SIREN ; ouvert sinon)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Voie d'entrée pour les associations dépourvues de numéro SIREN dont les annonces au Journal officiel sont antérieures à 2010 — leur numéro RNA n'est retrouvable par aucune source consultée ; conditionné à l'arbitrage de la section 7.3 | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Détection de la perte de validation chez le prestataire de paiement d'un compte qui encaisse déjà *(Mollie ; pour HelloAsso, la perte d'éligibilité est relue quotidiennement et arrête la collecte)*, alerte de la conformité et journal des changements d'état — **limite antérieure, déclarée comme écart ouvert le 12 octobre 2026**, la conduite à tenir (alerte sans coupure automatique, ou coupure automatique) restant à trancher. Mécanisme hors dispositif LCB-FT ; il conditionne l'actualité de la seconde condition du verrou cumulatif *(fiche Suivi de l'état du dossier chez le prestataire, point 6)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| HelloAsso, intégré en mode clés d'API le 2 novembre 2026 : l'analyse formelle de non-délégation (tierce introduction) n'a pas été conduite pour ce prestataire ; les scénarios de bout en bout sur l'environnement de test de HelloAsso restent à dérouler manuellement par l'équipe ; la portée de la limite de fréquence d'authentification de HelloAsso n'est pas précisée par sa documentation | *Sprint « Coexistence Mollie + HelloAsso »* |

**Responsabilité n° 4 — Gel des avoirs**

| Travail restant | Lien de suivi |
|---|---|
| Procédure interne de notification à la DG Trésor | [1216210853624509](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624509) · [1216210976716063](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716063) |
| Réactivation des contrôles de refus de modification au niveau base de données et exécution de la vérification d'intégrité de la chaîne — *précisé le 12 novembre 2026* : une vérification quotidienne avec alerte technique et un refus de la remise à zéro du registre sont écrits, applicables au déploiement ; *précisé le 21 août 2026* : l'application des migrations concernées est désormais couverte par un contrôle automatisé, l'effet du garde-fou d'immuabilité ne l'est pas *(section 1)*, et le motif d'environnement invoqué pour désactiver les deux contrôles n'est plus exact | [1216210853624519](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624519) |
| Re-criblage périodique automatique des associations et des dons déjà contrôlés | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Envoi d'un courriel en cas d'échec de synchronisation du registre *(précisé le 17 décembre 2026 : l'alerte dans l'espace de conformité est livrée)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Traçabilité de la simple consultation d'un dossier d'alerte — **toujours ouvert pour un dossier d'alerte**. Pour l'espace de travail « Associations » de la conformité (27 août 2026), l'**ouverture** d'un dossier association et l'**ouverture** du détail d'une campagne sont tracées (journal `ASSOCIATION_DOSSIER_CONSULTED` / `CAMPAIGN_DOSSIER_CONSULTED`), vérifié par contrôles automatisés, **non encore déployé**. Portée limitée à l'ouverture du dossier : la liste des campagnes d'une association, l'historique d'acceptation CGU/CGV d'une association, et l'historique d'acceptation CGU/CGV des donateurs d'une campagne — ces deux derniers exposent des noms et emails de signataires — se lisent chacun sans écriture de journal propre. *Précisé le 17 décembre 2026* : il en va de même de la consultation du journal d'audit depuis le tableau de bord de la conformité, désormais possible sur tout l'historique avec le contenu brut de chaque entrée | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Couverture automatisée des deux scénarios de filtrage déclarés par la fiche *Filtrage à l'entrée en relation* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Vérification d'identité du donateur (KYC donateur) | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Délai maximal de traitement d'une alerte et relance sur alerte non traitée — **conditionné par un prérequis de procédure** (le délai cible n'est pas fixé) | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Notification de la fonction conformité sur alerte de criblage impossible | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Compte de base de données distinct pour l'application — l'application et l'évolution du schéma partagent aujourd'hui le compte propriétaire du journal d'audit, qui peut se rendre les droits retirés et supprimer les déclencheurs *(constat d'audit du 12 novembre 2026)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Empreinte à clé, ou ancrage du dernier maillon hors de la base, pour la chaîne du journal d'audit — l'empreinte actuelle, sans clé, ne détecte ni une réécriture complète de la fin de chaîne ni la suppression des derniers enregistrements *(constat d'audit du 12 novembre 2026)* | *Aucune tâche de suivi identifiée dans le référentiel de projet* |

**Responsabilité n° 5 — Surveillance des opérations atypiques et déclaration** *(non engagée)*

| Travail restant | Lien de suivi |
|---|---|
| Détection du fractionnement — agrégation par donateur et par projet sur six mois glissants | [1216210853624511](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624511) |
| Moteur de règles d'atypie — montant, vélocité, géographie | [1216210853624512](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624512) |
| Back-office de revue des alertes — classer, examen renforcé, déclarer | [1216210853624513](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624513) |
| Modèle de dossier de soupçon pré-remplissant les champs ERMES | [1216210853624514](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624514) |

Le dépôt d'une déclaration dans ERMES restera **manuel** : TRACFIN ne publie aucune interface applicative. Aucune intégration n'est prévue ni ne sera construite.

**Responsabilité n° 6 — Conservation des documents et rapport annuel** *(non engagée)*

| Travail restant | Lien de suivi |
|---|---|
| Archivage immuable des pièces justificatives — versionnement sans réécriture et chiffrement | [1216210853624518](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624518) |
| Politique de rétention à cinq ans et purge par anonymisation — identité effacée, ligne comptable conservée | [1216210853624517](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624517) |
| Revue de sécurité du dispositif — **conduite le 20 août 2026 et consignée** (`docs/security/audit-2026-08-20.md`). Un constat critique et six constats majeurs ont été corrigés, dont la voie de contournement du cloisonnement de la fonction conformité *(épique E1)*. **Trois risques sont explicitement acceptés en l'état et non corrigés** : un défaut de cloisonnement entre associations sur les bénéficiaires de virement, la durée de validité des jetons d'accès jointe à un profil de base permissif, et la contradiction de configuration sur la simulation de la chaîne en production. Ces acceptations sont à confirmer ou à revoir avant la mise en production, la revue ayant été conduite hors production et sans données réelles | [1216210853624519](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624519) |
| Traçage des refus et instrumentation des métriques du rapport annuel *(sous-tâche du générateur)* | [1217152626184665](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1217152626184665) |
| Générateur du rapport annuel IFP — publication avant le 30 juin | [1216210853624520](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624520) |

L'ordre entre les deux premiers travaux n'est pas indifférent : les pièces sont aujourd'hui stockées en clair et un remplacement s'opère par suppression puis insertion. Purger un stockage encore modifiable n'apporterait aucune garantie ; l'archivage immuable doit précéder la purge.

### 7.3 Points appelant un arbitrage de la commission juridique

Ces points ne sont pas des tâches de développement et ne portent aucune référence de suivi. Ils conditionnent néanmoins des travaux listés ci-dessus.

| Point ouvert | Ce qu'il conditionne |
|---|---|
| **Clé d'agrégation du donateur** — les comptes invités étant provisionnés automatiquement par le formulaire de don, deux dons d'une même personne peuvent porter deux profils distincts. Sans clé stable, la détection de fractionnement est vide de sens. | Détection du fractionnement — question la plus urgente de la responsabilité n° 5 |
| **Sens de « projet reçu »** — s'agit-il d'une étape éditoriale, une équipe CommonLink acceptant ou refusant un projet soumis, ou du seul franchissement des conditions techniques d'ouverture ? | Périmètre du traçage des refus et des métriques du rapport annuel |
| **Conservation de la référence des entrées du registre de gel** — la lecture retenue par la fiche *Preuve de correspondance* distingue le sujet criblé, dont l'identité figure au dossier, de l'entrée du registre, publication officielle publique. Si la commission la rejette, la table de preuve doit être revue. | Table de preuve des correspondances |
| **Seuil de rapprochement** — score composite phonétique + orthographique par blocs (DoubleMetaphone × Jaro-Winkler) au seuil de 0,85. Le seuil a été calibré pour l'ancien Jaro-Winkler plein-chaîne ; une recalibration empirique sur le registre en production est recommandée. Abaisser le rappel d'un criblage de sanctions est une décision juridique. | Volume de faux positifs soumis au responsable de la conformité |
| **Articulation entre le droit d'information des articles 13 et 14 du RGPD et les dérogations LCB-FT** | Information des personnes concernées par un criblage |
| **Alertes dépourvues d'éléments de preuve** — la preuve ne peut pas être reconstituée ; ces alertes doivent être traitées sur la base du journal seul, et cette limite mentionnée dans la motivation. | Traitement des alertes déjà émises |
| **Périmètre du premier exercice reporté** — la production n'encaisse rien à ce jour ; l'exercice démarrerait à la mise en production et non au 1er janvier 2026, ce qui change le périmètre du rapport dû avant le 30 juin 2027. | Générateur du rapport annuel IFP |
| **Statut d'adoption du document de classification des risques** — la version en vigueur porte une date d'adoption renseignée au 7 août 2026, la révision rédigée le 18 août 2026 porte la mention « à valider par le conseil », et le présent document comme le suivi de projet décrivent l'adoption comme un prérequis non satisfait. Ces trois énoncés ne peuvent être simultanément exacts ; la commission doit qualifier ce qui s'est tenu le 7 août 2026. | Version du document à mettre en vigueur, date d'adoption à retenir, et levée ou maintien du prérequis bloquant de la section 7.1 |
| **Contenu de la révision `2026-08-v2`** — retrait des fréquences chiffrées de réexamen au profit de la seule obligation de mise à jour continue et de réexamen sur événement, retrait de deux pièces jugées non imposées, statut du niveau « faible » comme allègement à justifier client par client. Ces choix réduisent des exigences internes en s'appuyant sur une lecture des textes qu'il appartient à la commission de valider. | Mise en vigueur de la révision ; contenu des mesures de vigilance opposables |
| **Acceptation des trois risques de sécurité maintenus** — cloisonnement inter-associations sur les bénéficiaires de virement, durée de validité des jetons d'accès et profil de base permissif, simulation de la chaîne en production. Acceptés par décision technique hors production ; leur maintien à l'ouverture de l'encaissement relève d'une appréciation qui dépasse la seule technique. | Conditions de la mise en production |
| **Entrée en relation des associations sans numéro SIREN et sans annonce récente** — leur numéro RNA n'est retrouvable par aucune source consultée. Deux issues : l'association saisit elle-même son numéro RNA, ce qui fait reposer l'identifiant sur une déclaration et non sur un registre, ou ces dossiers sont pris en charge hors parcours autonome. La première modifie la provenance de l'identifiant décrite au point 1 de l'épique E3. | Maintien effectif dans le périmètre des associations identifiées par leur seul numéro RNA |

### 7.4 Portes de mise en production

Deux travaux sont exigibles avant l'ouverture de l'encaissement, indépendamment de toute échéance calendaire : le **contrôle de gel au don** — livré — et le **traçage des refus** ([1217152626184665](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1217152626184665)), qui ne l'est pas. S'y ajoutent, comme conditions d'exploitation et non de développement, la désignation formelle des responsables et la régularisation de la procédure interne de notification à la DG Trésor.

**Deux portes s'y ajoutent au titre de la mise à jour du 21 août 2026.** La **réactivation des deux contrôles de refus de modification du journal** : l'immuabilité du journal des contrôles de gel est l'élément qui rend le dispositif opposable à un auditeur, et l'effet du garde-fou qui la produit n'est établi par aucun contrôle automatisé à ce jour (section 1). Et la **confirmation ou la revue des trois risques de sécurité acceptés en l'état** le 20 août 2026, cette acceptation ayant été prononcée sur un environnement sans données réelles (section 7.2, responsabilité n° 6).

---

*Document établi le 11 août 2026, mis à jour les 14, 17 et 21 août 2026 : état des livrables arrêté au 21 août 2026.*

*La mise à jour du 21 août porte sur les développements survenus depuis le 18 août 2026 et sur ce qu'ils modifient dans les affirmations du présent document. Six points en constituent la substance : la voie de contournement du cloisonnement de la fonction conformité, constatée et corrigée le 20 août 2026 (épique E1) ; l'état réel de la responsabilité n° 2 — absence de tout point d'entrée d'attribution d'un niveau de risque, révision du document de classification rédigée sans être mise en vigueur, divergence sur sa date d'adoption ; l'ouverture de l'entrée en relation aux associations dont le numéro RNA n'est pas connu, et les deux écarts de conception qu'elle rend significatifs (épique E3) ; l'indépendance désormais requise du déclencheur de mise à jour du registre de gel vis-à-vis du composant blockchain (épique E4) ; la portée exacte de la couverture automatisée des mécanismes de niveau base de données, qui établit l'application des migrations sans établir l'effet du garde-fou d'immuabilité ; et la tenue d'une revue de sécurité du dispositif, avec trois risques explicitement acceptés en l'état.*

*Complément du 12 octobre 2026 : suivi du dossier de l'association chez le prestataire de paiement (épique E3, section 6 et section 7.2) — sans modification de l'état des livrables du dispositif arrêté au 21 août 2026.*

*Complément du 2 novembre 2026 : prestataire de paiement attribué par association, changement par le curateur journalisé, intégration de HelloAsso en mode clés d'API avec trois nouvelles inscriptions au journal de conformité — `HELLOASSO_MANDATE_ACCEPTED`, `HELLOASSO_DISCONNECTED`, `HELLOASSO_PAYMENT_REVERSED` (épique E3, sections 5.1, 6 et 7.2) — sans modification de l'état des livrables du dispositif arrêté au 21 août 2026.*

*Complément du 26 novembre 2026 : défaut de lecture du numéro RNA dans la réponse du registre national des entreprises, constaté et corrigé dans le code (épique E3, point 1 et complément du 21 août) — les consultations antérieures restent incomplètes jusqu'à une nouvelle consultation par le curateur ; numéro RNA retrouvé à la création d'un compte par numéro SIREN et refus d'un numéro RNA déjà enregistré ; vérification de la clé HelloAsso précisée (numéro RNA retenu, motif affiché, organisation liée à une seule association, journal d'exploitation des vérifications) — section 7.2 mise à jour. Aucune de ces évolutions n'est encore déployée.*

*Complément du 6 décembre 2026 : mandat de prélèvement SEPA, hors dispositif LCB-FT — deux contrôles ajoutés en section 5.3 (mandat en vigueur exigé à la publication, collecte suspendue après une révocation) et neuvième fiche hors dispositif `mandat-prelevement-sepa.md` (section 6). Aucune de ces évolutions n'est encore déployée.*

*Complément du 16 décembre 2026 : facturation de la commission de CommonLink, hors dispositif LCB-FT — dixième fiche hors dispositif `facturation-commission.md` (section 6). Les étapes livrées sur la branche de la facturation partie 2 ne sont pas encore déployées.*

*Complément du 17 décembre 2026 : refus des publications douteuses du registre de gel et état réel de l'alerte sur échec de synchronisation (épique E4) — évolution non encore déployée.*

*Ce document est une synthèse de travaux en cours. Il sera mis à jour à chaque sprint livrant des éléments du dispositif LCB-FT.*
