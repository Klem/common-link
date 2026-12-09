# Contrôle des registres publics d'associations

**Fiche de contrôle — dispositif de lutte contre le blanchiment de capitaux et le financement du terrorisme (LCB-FT)**

| | |
|---|---|
| **Entité** | CommonLink |
| **Nature du document** | Fiche descriptive d'un contrôle mis en place, destinée à la commission juridique |
| **Responsabilité concernée** | Entrée en relation d'affaires et vérification de l'identité du client *(responsabilité n° 3 du dispositif interne, épique E3)* |
| **Référence de suivi interne** | Tâche Asana n° `1216210976716067` — « Intégrer l'API Entreprise (RNA + SIRENE, DJEPVA) » |
| **Lien de suivi** | https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210976716067 |
| **Priorité assignée** | P1 |
| **Date d'établissement** | 7 août 2026 — état décrit arrêté au 26 novembre 2026 |
| **État** | Réalisé et vérifié par contrôles automatisés. Non encore déployé — la mise en production de la plateforme est conditionnée à l'achèvement de l'ensemble du dispositif. Un défaut de lecture du numéro RNA, constaté et corrigé dans le code le 26 novembre 2026, est décrit au point 4.2 quater ; la correction n'est pas encore déployée. Les compléments des 8 et 9 décembre 2026 (point 4.2 quinquies — numéro SIREN ajouté depuis le profil ; numéro SIREN d'une association identifiée par ce numéro ; repli de la facturation sur le numéro SIREN de la consultation des registres) ne sont pas encore déployés. |
| **Rédacteur** | Équipe technique CommonLink |

---

## 1. Avertissement sur la portée de ce document

Ce document décrit **un seul contrôle**, portant sur un seul point du traitement d'un dossier
d'association par la plateforme.

Le dispositif LCB-FT de CommonLink est organisé en six responsabilités, dont celle-ci ne constitue
qu'un élément. Les autres sont à des stades d'avancement différents — certaines partiellement
réalisées, d'autres planifiées et non encore engagées ; leur état fait l'objet d'un suivi distinct
et est rappelé au point 7.

Aucune conclusion sur la conformité globale du dispositif ne peut être tirée de la présente fiche.

## 2. Le constat qui motive ce contrôle

La plateforme disposait d'un mécanisme de vérification de l'existence juridique des associations
auprès des registres publics. Ce mécanisme interrogeait quatre sources — le registre national des
entreprises, le fichier Sirene de l'INSEE, le Journal officiel des associations et le bulletin des
annonces civiles et commerciales — et conservait le résultat de chaque consultation de façon
inaltérable.

Ce mécanisme présentait **trois lacunes** au regard des obligations LCB-FT.

D'une part, aucune source ne fournissait les **représentants légaux** de l'association. Or, sans
liste de représentants, il est impossible de procéder au contrôle des mesures de gel des avoirs,
qui doit porter sur les personnes physiques agissant au nom d'une entité — et pas seulement sur
l'entité elle-même. La collecte de ces informations est un prérequis au filtrage.

D'autre part, le **répertoire national des associations (RNA)**, géré par la Direction de la
jeunesse, de l'éducation populaire et de la vie associative (DJEPVA), n'était pas exploité alors
qu'il constitue la source de référence officielle pour l'existence et le statut des associations
déclarées en France.

Enfin, trois des quatre consultations étaient **conditionnées à la présence d'un numéro SIREN**
dans le dossier. Une association déclarée en préfecture reçoit un numéro RNA ; le numéro SIREN,
lui, n'est attribué que si l'association en fait la demande — typiquement lorsqu'elle emploie du
personnel, perçoit des subventions publiques ou exerce une activité assujettie. **Une association
régulièrement déclarée peut donc n'avoir aucun numéro SIREN.** Un tel dossier ressortait du
contrôle sans statut d'activité, sans catégorie juridique, sans représentants et sans vérification
des procédures collectives — et l'opérateur ne pouvait distinguer une association réellement
introuvable d'une association simplement dépourvue de SIREN.

## 3. Pourquoi ces lacunes existaient

Le mécanisme de vérification avait été conçu en prenant appui sur les sources disponibles à travers
des API ouvertes interrogeables sans démarche administrative préalable. Les données du répertoire
national des associations n'avaient pas été intégrées à la liste de ces sources.

La question des représentants légaux n'avait pas été traitée pour des raisons distinctes : les
sources déjà interrogées retournent cette information, mais elle n'était pas extraite ni conservée
— le mécanisme se limitait à répondre à la question « cette association existe-t-elle ? » sans
collecter les données qui permettraient, à l'étape suivante, de contrôler les personnes qui la
représentent.

La dépendance au numéro SIREN, enfin, tenait à l'ordre dans lequel les sources avaient été
intégrées : le fichier Sirene et le bulletin des annonces civiles et commerciales s'interrogent par
ce numéro, et le registre national des entreprises avait été raccordé sur le même identifiant alors
qu'il accepte également le numéro RNA.

Aucun incident n'est survenu du fait de ces lacunes. La plateforme n'encaisse aucun don réel à ce
jour.

## 4. Le contrôle mis en place

### 4.1 Les données collectées

**Représentants légaux.** À chaque consultation des registres, la liste des représentants légaux
retournée par les sources est extraite et conservée dans la ligne de contrôle, sous la forme de
noms. Cette information est relisible par l'opérateur qui examine le dossier. Elle constitue une
partie du périmètre des personnes soumises au filtrage des mesures de gel des avoirs, traité par
la fiche *E4 — Contrôle de gel des avoirs à l'entrée en relation d'affaires*.

**Statut d'activité au RNA.** Le résultat conserve si l'association est déclarée active au
répertoire national des associations. Cette donnée est obtenue par l'intermédiaire du registre
national des entreprises, qui agrège les données du RNA et les expose par une API ouverte — le
répertoire national des associations ne proposant pas d'interface publique interrogeable sans
démarche administrative préalable.

**Catégorie juridique INSEE.** La catégorie juridique attribuée par l'INSEE est captée et
conservée. Elle fonde le **verdict de périmètre**, décrit par la fiche *E3 — Contrôle automatique
du périmètre d'intervention de la plateforme*, qui fait autorité sur la liste des formes juridiques
acceptées et sur les effets de ce verdict.

**Numéro SIREN résolu.** Le numéro SIREN retenu dans une ligne de contrôle peut provenir des
registres et non de la déclaration de l'association. Il est conservé comme les autres éléments, de
façon inaltérable, avec l'identité de l'opérateur ayant déclenché la consultation. **Le dossier de
l'association n'est pas modifié** : le numéro résolu n'est pas reporté sur les données déclaratives.

Le principe des sources existantes est conservé : chaque appel est isolé, son échec n'interrompt pas
le contrôle et produit un avertissement tracé dans le résultat.

### 4.2 L'identification ne dépend pas d'un numéro SIREN

**Le numéro SIREN n'est un préalable à aucune consultation.** La première consultation interroge le
registre national des entreprises par le numéro RNA lorsque le SIREN n'est pas connu.
L'enregistrement retourné porte le numéro SIREN de l'association, qui alimente à son tour les
consultations qui en dépendent — fichier Sirene de l'INSEE et bulletin des annonces civiles et
commerciales. Une association identifiée par son seul RNA bénéficie ainsi de la totalité des
consultations.

**Un enregistrement n'est retenu que sur correspondance exacte du numéro RNA.** L'interface du
registre des entreprises est un moteur de recherche : interrogé par un numéro RNA, il peut retourner
plusieurs entités et ne garantit pas que l'entité recherchée figure en tête. Le contrôle parcourt
l'ensemble des réponses et n'exploite que celle dont le numéro RNA correspond exactement à celui du
dossier. En l'absence de correspondance, aucune donnée n'est retenue.

**L'absence du registre des entreprises n'est pas une inexistence.** Ce registre ne recense que les
entités titulaires d'un SIREN. Une association qui n'y figure pas n'en est pas moins régulièrement
déclarée. Le résultat porte « indéterminé » et non « inexistante » dans cette situation.

**Le statut d'activité peut être établi par le Journal officiel des associations.** La consultation
du Journal officiel s'effectue sur le numéro RNA — celui du dossier, ou à défaut celui que
l'enregistrement du registre des entreprises fait apparaître. Une association identifiée par son
seul numéro SIREN dont l'enregistrement ne porte aucun numéro RNA échappe donc à cette consultation :
ni publication, ni avis de dissolution ne sont recherchés pour elle, et le dossier n'en porte pas
mention comme d'une absence de résultat mais comme d'une consultation non effectuée. Pour une
association absente du registre des entreprises, le Journal officiel est la seule source
disponible : une publication la concernant, sans avis de dissolution, établit qu'elle est toujours
en activité. Deux limites sont posées délibérément — l'absence de publication n'est jamais
interprétée comme une inactivité (le statut reste indéterminé), et si la consultation du registre
des entreprises a échoué, le statut reste indéterminé plutôt que d'être établi par une source de
second rang : une panne de la source principale doit rester visible dans le dossier.

**Les avis de dissolution sont recherchés du plus récent au plus ancien.** La consultation du
Journal officiel retourne une tranche d'avis ; demandée sans ordre, elle pourrait laisser échapper
un avis de dissolution pour une association ayant fait l'objet de nombreuses publications. L'ordre
décroissant est celui dans lequel un avis de dissolution — dernier événement de la vie d'une
association — se trouve nécessairement.

### 4.2 bis Complément du 21 août 2026 — l'entrée par un numéro SIREN auto-déclaré

Le point 4.2 décrit le cas d'une association identifiée par son seul numéro RNA. Depuis le
18 août 2026, le cas symétrique existe : une association qui détient un numéro SIREN mais dont le
numéro RNA n'est pas connu peut créer son compte en saisissant elle-même son numéro SIREN, sans
passer par la recherche assistée dans les registres. Trois conséquences sont portées à la
connaissance de la commission.

**Le numéro saisi est un numéro déclaré, non un numéro vérifié à la saisie.** La création du compte
ne consulte aucun registre : elle enregistre ce que l'association déclare. La vérification reste
entièrement portée par la consultation des registres décrite dans la présente fiche, déclenchée
ultérieurement par le curateur lors de l'instruction du dossier. Ce séquencement est inchangé et
c'est le verrou de vérification avant ouverture de collecte qui garantit qu'aucune collecte ne
s'ouvre sur un dossier non instruit. *(Mise à jour du 26 novembre 2026 : la création du compte
consulte désormais le registre national des entreprises pour un seul usage — retrouver le numéro
RNA associé au numéro SIREN déclaré ; voir le point 4.2 quater. Cette consultation ne vérifie pas
le dossier et ne se substitue pas à celle du curateur.)*

**Un même numéro SIREN ne peut pas être enregistré deux fois.** La création du compte est refusée
lorsque le numéro déclaré est déjà porté par une autre association, les deux emplacements où ce
numéro peut être stocké étant examinés. Cette unicité est assurée par le logiciel et **non par une
contrainte de la base de données** : les colonnes concernées n'en portent pas. Un enregistrement
effectué par un autre chemin que la création de compte — reprise de données, intervention directe en
base — n'est donc pas couvert. Le contrôle est par ailleurs délibérément limité au numéro SIREN : la
voie d'entrée par numéro RNA conserve son comportement antérieur et n'oppose aucun refus en cas de
doublon. *(Mise à jour du 26 novembre 2026 : ce n'est plus le cas. Un numéro RNA déjà porté par une
autre association est désormais refusé à la création du compte, qu'il ait été choisi par
l'association ou retrouvé à partir de son numéro SIREN — voir le point 4.2 quater. Cette unicité est,
elle aussi, assurée par le logiciel seul, sans contrainte de la base de données.)*

**Écart signalé le 21 août 2026, corrigé le 18 septembre 2026 — la garantie de correspondance exacte n'était pas symétrique.** Le point 4.2 énonce
qu'un enregistrement du registre national des entreprises n'est retenu que si son numéro RNA
correspond exactement à celui du dossier. Cette vérification n'a pas d'équivalent sur la voie du
numéro SIREN : l'interrogation étant faite par un moteur de recherche en texte intégral, c'est le
premier enregistrement retourné qui est retenu, sans qu'il soit vérifié que le numéro SIREN qu'il
porte est bien celui du dossier. Ce comportement était sans portée pratique lorsque les numéros
SIREN présents en base provenaient de reprises de données ; il en acquiert une depuis que le numéro
est saisi par l'association elle-même. Les conséquences seraient l'attribution au dossier de la
catégorie juridique, du statut et des dirigeants d'une autre entité — c'est-à-dire, en aval, un
verdict de périmètre et un périmètre de criblage portant sur la mauvaise personne morale. Aucune
correspondance erronée n'a été constatée ; le point est signalé comme un écart de conception à
corriger, non comme un incident.

*Mise à jour du 18 septembre 2026 — cet écart est corrigé.* La voie du numéro SIREN retient
désormais, comme la voie du numéro RNA, uniquement l'enregistrement dont le numéro SIREN est
exactement celui du dossier ; en l'absence de correspondance, aucune donnée n'est retenue. La
garantie énoncée en 4.2 vaut donc sur les deux voies.

### 4.2 ter Complément du 18 septembre 2026 — ce que contenait réellement l'identifiant du dossier

Les garanties énoncées en 4.2 supposent que le numéro RNA porté au dossier en soit un. Un relevé du
18 septembre 2026 établit que ce n'était pas toujours le cas.

À la création de compte, l'association se cherche dans le Journal officiel des associations et le
numéro retenu était le champ `numero_rna` de l'annonce. Ce champ ne porte un numéro RNA que pour les
annonces publiées après la création du répertoire (2009-2010) ; pour les annonces antérieures il
porte le numéro d'ordre de l'annonce dans son numéro de parution, préfixé `ASS`, lequel recommence à
chaque parution. La valeur `ASS01469` est ainsi portée par 806 annonces appartenant à des
associations distinctes, et 3 198 411 des 5 189 401 annonces du jeu de données — 62 % — sont de
cette forme.

**Effet sur le présent contrôle.** Une telle valeur n'étant pas reconnue comme un numéro RNA, le
contrôle n'empruntait pas la voie décrite en 4.2 : elle était traitée comme un numéro SIREN,
c'est-à-dire versée sur la voie dépourvue de vérification de correspondance exacte signalée en
4.2 bis, et la consultation du Journal officiel — qui s'effectue sur le numéro RNA — n'avait pas
lieu. La garantie de correspondance exacte du numéro RNA énoncée en 4.2 restait exacte en elle-même,
mais ne s'appliquait pas à ces dossiers.

**Aucun dossier existant n'est concerné.** Aucune association enregistrée à ce jour ne porte une
valeur de cette forme ; aucune reprise de données n'est nécessaire et aucune correspondance erronée
n'a été constatée.

**Correction apportée le 18 septembre 2026.** À la création de compte, une valeur qui n'est pas un
numéro RNA n'est plus présentée comme telle ni enregistrée. Le numéro RNA est recherché au registre
national des entreprises à partir du nom et du code postal portés par l'annonce et n'est retenu que
si un seul numéro y répond ; à défaut la création s'interrompt sans rien enregistrer. Ce registre ne
recensant que les titulaires d'un numéro SIREN, cette recherche n'aboutit que pour les associations
qui en détiennent un : pour les autres, l'interruption est l'issue ordinaire et non le cas limite.

**Deux corrections complémentaires ont été apportées le même jour, côté serveur.** Le format de
l'identifiant y est désormais contrôlé — une valeur qui n'est ni un numéro RNA ni un numéro SIREN est
refusée à la création comme à la mise à jour du profil, de sorte qu'une requête adressée directement
au serveur ne contourne plus la règle de l'écran — et le présent contrôle n'interprète plus une telle
valeur comme un numéro SIREN : les deux clés restent absentes et le contrôle se déclare
inexploitable, au lieu d'interroger le registre au hasard. La vérification de correspondance exacte
sur la voie du numéro SIREN, signalée en 4.2 bis, est fermée le même jour.

**Ce que la correction ne couvre pas.** Le registre
national des entreprises ne recensant que les titulaires d'un numéro SIREN, une association qui n'en
détient aucun et dont les annonces sont antérieures à 2010 ne peut plus créer son compte : son
numéro RNA n'est retrouvable par aucune des sources consultées — aucune des cinq annonces anciennes
éprouvées le 18 septembre 2026 n'a pu être résolue. Cette restriction contredit le principe énoncé
en 4.2, selon lequel une association identifiée par son seul numéro RNA accède à la totalité des
consultations ; elle appelle un arbitrage, porté en section 7.3 de la synthèse fonctionnelle.

### 4.2 quater Complément du 26 novembre 2026 — le numéro RNA n'était pas lu dans la réponse du registre

**Le constat.** Le registre national des entreprises place le numéro RNA d'une entité dans une
rubrique de « compléments » de sa réponse, et non au premier niveau de celle-ci. Le contrôle le
cherchait au premier niveau et ne le trouvait donc jamais. Le défaut a été mis en évidence le
26 novembre 2026 en comparant la réponse réelle du registre aux données conservées : en production,
la ligne de contrôle du dossier identifié par son numéro RNA ne porte aucun numéro SIREN, et celle
du dossier identifié par son numéro SIREN ne porte aucun numéro RNA. Les contrôles automatisés ne
l'avaient pas révélé parce que les réponses simulées qu'ils utilisaient plaçaient le numéro RNA au
premier niveau, contrairement à la réponse réelle.

**Ce que le défaut rendait inexact dans la présente fiche, jusqu'à sa correction.**

- *Dossiers identifiés par leur numéro RNA.* La correspondance exacte du numéro RNA exigée au point
  4.2 n'était jamais satisfaite : aucun enregistrement n'était retenu, aucun numéro SIREN n'était
  résolu, et les consultations du fichier Sirene et du bulletin des annonces civiles et commerciales
  n'avaient pas lieu. Aucune catégorie juridique n'était captée — le verdict de périmètre restait
  « indéterminé », qui n'est pas bloquant — et aucun représentant n'était collecté auprès de ce
  registre. L'énoncé du point 4.2 selon lequel « une association identifiée par son seul RNA
  bénéficie ainsi de la totalité des consultations » ne se vérifiait pas. La consultation du Journal
  officiel, qui s'effectue sur le numéro RNA du dossier, avait bien lieu.
- *Dossiers identifiés par leur numéro SIREN.* L'enregistrement était retenu, mais son numéro RNA
  n'était pas lu : la consultation du Journal officiel n'avait jamais lieu pour ces dossiers, même
  lorsque le registre leur connaissait un numéro RNA.

**La correction.** Le numéro RNA est désormais lu à l'emplacement où le registre le place, le
premier niveau restant lu à titre de repli ; un numéro retrouvé n'est retenu que s'il a la forme
d'un numéro RNA. La lecture de la réponse du registre est commune au présent contrôle et à la
création de compte décrite ci-dessous, afin que les deux ne puissent plus diverger. Les réponses
simulées des contrôles automatisés ont été alignées sur la réponse réelle. Correction livrée dans le
code, non encore déployée.

**Ce que la correction ne fait pas.** Les lignes de contrôle étant inaltérables, les consultations
effectuées avant la correction — y compris celles retenues comme fondement d'une décision
d'approbation — conservent leur contenu incomplet. Aucune reconsultation automatique n'est lancée et
aucune reprise de données n'est effectuée : obtenir un résultat complet pour un dossier déjà
instruit suppose une nouvelle consultation déclenchée par le curateur.

**Numéro RNA retrouvé à la création d'un compte par numéro SIREN.** Lorsqu'une association crée son
compte avec son numéro SIREN, le serveur — et non le navigateur — interroge le registre national
des entreprises, ne retient que l'enregistrement portant exactement ce numéro SIREN et en lit le
numéro RNA, s'il en a la forme. Ce numéro devient l'identifiant principal du dossier ; le numéro
SIREN est conservé dans son emplacement propre. La consultation est limitée à deux secondes pour la connexion et deux pour la réponse, et
n'est jamais bloquante : en cas d'échec ou d'absence de numéro RNA, le numéro SIREN reste
l'identifiant principal, comme auparavant. Les dossiers existants ne sont pas modifiés. Cette
consultation ne vérifie rien : elle ne fait que compléter l'identifiant, la vérification restant
celle du curateur.

**Effet sur l'écart signalé au point 4.2.** Une association identifiée par son numéro SIREN
échappait à la consultation du Journal officiel lorsque son enregistrement ne portait aucun numéro
RNA. Cet écart est désormais refermé pour les associations dont le registre connaît un numéro RNA —
qu'il ait été retrouvé à la création du compte ou lu lors de la consultation du curateur. Il demeure
pour celles auxquelles le registre n'en associe aucun.

**Unicité du numéro RNA.** Un numéro RNA déjà porté par une autre association est refusé à la
création du compte, sur les deux voies d'entrée : numéro RNA retenu par l'association, ou numéro
RNA retrouvé à partir de son numéro SIREN. Sans ce refus, la même association aurait pu être
enregistrée deux fois, une fois par chaque voie. Comme pour le numéro SIREN, cette unicité est
assurée par le logiciel et non par une contrainte de la base de données. **Elle n'est pas complète** :
le refus porte sur l'identifiant principal des dossiers existants. Un dossier dont l'identifiant
principal est resté le numéro SIREN — créé avant le 26 novembre 2026, ou créé alors que le registre
était injoignable — n'empêche pas la même association de s'inscrire ensuite par son numéro RNA.

### 4.2 quinquies Complément du 8 décembre 2026 — le numéro SIREN ajouté par l'association depuis son profil

*Non encore déployé.* La facturation de la commission de CommonLink par l'intermédiaire de Qonto
transmet à Qonto, avant chaque facture, un numéro SIREN, qui sert à la fois d'identifiant
fiscal du client et d'adresse de facturation électronique : celui du dossier ; à défaut, depuis le
9 décembre 2026, celui que conserve la consultation des registres retenue pour l'examen du dossier
(repli décrit ci-dessous) ; à défaut, le numéro RNA, sans adresse de facturation électronique. Le service qui
prépare ces données est appelé par l'émission des factures (complément du 9 décembre 2026, non encore
déployé), juste avant la création de chaque facture chez Qonto. Une association inscrite par son numéro RNA n'a de numéro SIREN
dans son dossier que si elle l'a saisi elle-même dans son profil : il n'est pas demandé à
l'inscription, et le numéro SIREN retrouvé par la consultation du curateur reste dans la ligne de
contrôle sans être reporté dans le dossier (point 4.1). Le champ SIREN de l'écran « Informations » du profil, qui existait déjà, est intitulé
désormais « SIREN, si votre association en a un » et reste facultatif. Les règles qui l'encadrent
sont désormais les suivantes :

- **Format.** Exactement neuf chiffres, contrôlé à l'écran et par le serveur. La règle antérieure
  admettait neuf caractères alphanumériques.
- **Ajout possible après la vérification, modification impossible ensuite.** Le champ était
  verrouillé dès la vérification du dossier par le curateur. Une association vérifiée qui n'a pas de
  numéro SIREN peut désormais en ajouter un ; une fois un numéro enregistré sur un dossier vérifié, il
  ne peut plus être modifié. Avant la vérification, il reste modifiable, sauf pour une association
  identifiée par son numéro SIREN (point suivant).
- **Association identifiée par son numéro SIREN** *(complément du 9 décembre 2026)*. Une association
  inscrite par un numéro SIREN pour lequel le registre ne connaissait aucun numéro RNA garde ce numéro
  comme identifiant principal (points 4.2 bis et 4.2 quater). Elle ne peut enregistrer dans ce champ
  que ce même numéro : tout autre numéro est refusé par le serveur, avant comme après la vérification
  du dossier. À l'écran, le champ est prérempli avec ce numéro et verrouillé.
- **Un numéro n'est jamais effacé.** Un champ vidé laisse le numéro enregistré en place ; la règle
  antérieure l'effaçait tant que le dossier n'était pas vérifié.
- **Unicité.** Un numéro déjà porté par une autre association — comme numéro SIREN ou comme
  identifiant principal — est refusé, ce que la création de compte faisait déjà (point 4.2 bis). Ce
  refus est assuré par le logiciel et non par une contrainte de la base de données ; un index non
  unique (migration **V115**) sert seulement à accélérer la recherche. Il ne couvre pas un numéro
  inscrit par un autre chemin (reprise de données, intervention directe en base).
- **Cohérence avec le numéro RNA, sans garantie.** Pour une association identifiée par son numéro
  RNA, le serveur interroge le registre national des entreprises (consultation limitée à deux
  secondes pour la connexion et deux pour la réponse), ne retient que l'enregistrement portant exactement le numéro SIREN saisi et refuse ce
  numéro si cet enregistrement porte un **autre** numéro RNA. Si l'enregistrement ne porte aucun
  numéro RNA, s'il n'est pas trouvé ou si le registre est injoignable, le numéro est accepté. Cette
  consultation ne vérifie pas le dossier et ne se substitue pas à celle du curateur.

**Repli de la facturation sur le numéro SIREN de la consultation des registres** *(complément du
9 décembre 2026)*. Pour une association dont le dossier ne porte pas de numéro SIREN de neuf
chiffres, le service de facturation relit, à chaque préparation des données, le numéro SIREN
conservé dans la ligne d'une seule consultation des registres déclenchée par le curateur
(point 4.1), choisie ainsi : celle que le curateur a figée en rendant sa décision sur le
dossier ; à défaut de décision (ou si cette ligne
n'existe plus), la plus récente. Ce numéro est le numéro SIREN du dossier à la date de cette
consultation s'il en avait un, sinon celui de l'enregistrement du registre national des entreprises
portant exactement le numéro RNA du dossier. Il devient l'identifiant fiscal du client et son
adresse de facturation électronique. Il n'est jamais recopié dans le dossier. Un numéro qui ne
compte pas exactement neuf chiffres est ignoré, sans recours à une autre consultation : une
consultation figée par la décision qui ne porte pas de numéro valable laisse transmettre le numéro
RNA, même si une consultation plus récente en porte un. Sans consultation ou sans numéro valable,
le numéro RNA est transmis.

**Ce que ce complément ne couvre pas.** Un numéro SIREN ajouté après la vérification du dossier ne
déclenche aucune nouvelle consultation du curateur et n'est examiné par lui qu'à sa prochaine
consultation, s'il en déclenche une. Les numéros déjà enregistrés ne sont pas revérifiés et aucune
reprise de données n'est effectuée. Le numéro SIREN repris de la consultation des registres n'est
pas soumis à l'association pour confirmation, et les règles du champ du profil (unicité, cohérence
avec le numéro RNA) ne lui sont pas appliquées : sa fiabilité est celle de la consultation dont il
provient.

### 4.3 Deux caractéristiques à souligner devant la commission

**Le contrôle est informatif, à une exception près.** Ni le résultat des consultations, ni la
présence ou l'absence de représentants, ni le statut RNA ne déclenchent d'approbation ou de rejet
automatique du dossier. L'ensemble des informations produites est mis à la disposition de
l'opérateur chargé de l'examen, qui seul peut prendre une décision. **L'exception est le verdict de
périmètre** : établi à partir de la catégorie juridique captée ici, il est bloquant — une entité
établie hors du périmètre de la loi de 1901 ne peut être approuvée. Ce verdict s'applique à tout
dossier dont la catégorie juridique est connue, y compris ceux identifiés par leur seul numéro RNA.
Ses effets sont décrits par la fiche de périmètre. *(Mise à jour du 26 novembre 2026 : jusqu'à la
correction décrite au point 4.2 quater, la catégorie juridique n'était jamais captée pour les
dossiers identifiés par leur numéro RNA ; le verdict y restait « indéterminé » et n'a donc pu
bloquer aucun d'entre eux.)*

**Le contrôle est déclenché exclusivement à la main d'un opérateur.** Aucun événement dans le cycle
de vie d'un dossier — dépôt, modification, première connexion — ne déclenche automatiquement une
consultation des registres. L'interrogation est une action explicite, tracée avec l'identité de
l'opérateur qui l'a initiée. Cette contrainte a été arrêtée délibérément (décision interne D9) pour
éviter que des interrogations non maîtrisées ne produisent des données incomplètes ou contradictoires
dans le dossier.

### 4.4 Lisibilité de l'écran d'examen

Une association sans SIREN est nécessairement absente du registre national des entreprises, qui ne
recense que les entités titulaires d'un tel numéro. Cette absence et une panne de la source sont
deux situations distinctes, présentées comme telles à l'opérateur : confondues sous une même mention
« vérification indisponible », elles conduiraient l'opérateur à conclure à tort qu'un contrôle n'a
pas pu être effectué. La catégorie juridique ayant fondé le verdict de périmètre — ainsi que la
liste des formes acceptées — est affichée à l'opérateur.

## 5. Les éléments de preuve

Les scénarios suivants sont couverts par des contrôles automatisés, réexécutés à chaque modification
du logiciel.

**Côté serveur**

| Scénario vérifié | Résultat attendu |
|---|---|
| Les représentants retournés par le registre des entreprises sont extraits lors d'une consultation | Les noms des dirigeants sont présents dans le résultat |
| Les représentants sont relisibles depuis la ligne de contrôle conservée | La liste est relisible sans nouvelle interrogation des registres |
| La source du statut RNA répond | Le statut d'activité au RNA est conservé dans la ligne de contrôle |
| La source du statut RNA est indisponible | Un avertissement est tracé, le statut reste indéterminé, le contrôle aboutit malgré tout |
| Une seconde consultation est déclenchée | Deux enregistrements distincts sont créés, le précédent n'est pas modifié (caractère immuable) |
| Association identifiée par son seul RNA, présente dans les registres | Le registre est interrogé par le RNA, le SIREN est résolu, les consultations INSEE et annonces civiles s'exécutent, statut d'activité et représentants sont conservés *(scénario vérifié jusqu'au 26 novembre 2026 sur une réponse simulée non conforme à la réponse réelle ; voir le point 4.2 quater)* |
| Réponse du registre sous sa forme réelle, numéro RNA placé dans les « compléments » *(ajouté le 26 novembre 2026)* | Le numéro RNA est lu ; il est retenu pour la consultation du Journal officiel |
| Création de compte par numéro SIREN, registre connaissant un numéro RNA *(ajouté le 26 novembre 2026)* | Le numéro RNA devient l'identifiant principal, le numéro SIREN est conservé à part |
| Création de compte par numéro SIREN, registre indisponible, sans numéro RNA, ou réponse portant un autre SIREN en tête *(ajouté le 26 novembre 2026)* | Aucune erreur ; seul l'enregistrement au SIREN exact est lu ; à défaut le numéro SIREN reste l'identifiant principal |
| Création de compte avec un numéro RNA — choisi ou retrouvé — déjà porté par une autre association *(ajouté le 26 novembre 2026)* | La création est refusée, rien n'est enregistré |
| Le registre retourne une entité dont le RNA ne correspond pas | L'enregistrement est écarté, aucune donnée n'est retenue, aucun SIREN n'est adopté |
| Association sans SIREN absente du registre des entreprises | L'existence reste indéterminée, et non « inexistante » |
| Association absente du registre, publication au Journal officiel sans dissolution | Le statut d'activité est établi comme actif |
| Avis de dissolution publié au Journal officiel | Le statut d'activité est établi comme inactif |
| Aucune publication au Journal officiel pour ce RNA | Le statut d'activité reste indéterminé |
| Consultation du Journal officiel | Les avis sont demandés du plus récent au plus ancien, l'ordre de tri est effectivement transmis à la source |

**Côté écran d'examen**

| Scénario vérifié | Résultat attendu |
|---|---|
| Association absente du registre des entreprises, aucune source en échec | L'écran indique « non répertoriée » et non « vérification indisponible » |
| Consultations INSEE et annonces civiles non effectuées faute de SIREN | Le motif affiché est l'absence de numéro SIREN, non une panne |
| Consultation du registre des entreprises réellement en échec | L'écran indique « vérification indisponible » et le motif de panne |
| Catégorie juridique connue et libellée | Le code et son libellé sont affichés à l'opérateur |
| Catégorie juridique connue mais sans libellé référencé | Le code brut est affiché, sans libellé erroné |
| Catégorie juridique non récupérée | L'absence est indiquée explicitement |

Le contrôle vérifiant que le statut d'activité reste indéterminé lorsque la source principale est
indisponible couvre également le cas d'un repli sur le Journal officiel.

L'ensemble des contrôles automatisés de la plateforme a été exécuté, sans régression sur les
fonctionnements existants.

## 6. Ce que ce contrôle ne couvre pas

Cette précision est apportée pour éviter toute lecture extensive de la présente fiche.

Ce contrôle collecte les représentants légaux, vérifie l'existence de l'association et capte sa
catégorie juridique. **Il ne constitue pas un contrôle des mesures de gel des avoirs.** En
particulier, il ne couvre pas :

- le **filtrage des représentants collectés contre le registre des mesures de gel** — la collecte
  décrite ici en est le prérequis ; le filtrage lui-même relève de la fiche *E4 — Contrôle de gel
  des avoirs à l'entrée en relation d'affaires*, **livrée** ;
- l'**identification complète des bénéficiaires effectifs** au sens de la réglementation, qui
  dépasse la seule liste des représentants déclarés — *traitée par la fiche E3 — Identification des
  bénéficiaires effectifs d'une association, livrée* ;
- les **effets du verdict de périmètre** et la liste des formes juridiques acceptées, qui relèvent
  de la fiche *E3 — Contrôle automatique du périmètre d'intervention de la plateforme*, **livrée** ;
- la **vérification du numéro déclaré au moment de la création du compte** — depuis le 18 septembre
  2026 son **format** est contrôlé à la création comme à la mise à jour du profil ; depuis le
  26 novembre 2026, le registre est consulté à ce moment pour retrouver le numéro RNA associé à un
  numéro SIREN, sans rien vérifier : la vérification reste portée par la consultation décrite ici,
  déclenchée ultérieurement par le curateur *(voir le point 4.2 quater)* ;
- l'**unicité des numéros SIREN et RNA au niveau de la base de données** — elle est assurée par le
  logiciel sur la seule voie de création de compte, sans contrainte de schéma *(voir les points
  4.2 bis et 4.2 quater)* ;
- la **reconsultation des dossiers instruits avant le 26 novembre 2026** — leurs lignes de contrôle
  restent incomplètes tant que le curateur n'a pas déclenché une nouvelle consultation *(voir le
  point 4.2 quater)* ;
- la **reconsultation périodique des registres** pour les associations déjà en relation d'affaires
  — la consultation reste déclenchée à la main d'un opérateur (décision interne D9) et **aucune
  reconsultation programmée n'est en place** ; un changement de dirigeant, une dissolution ou une
  radiation survenus après l'entrée en relation ne sont donc pas détectés d'eux-mêmes ;
- la **surveillance des opérations atypiques** et la déclaration de soupçon ;
- la **conservation** des pièces justificatives et le **rapport annuel** d'activité.

La qualification de la forme juridique par le verdict de périmètre ne dit rien de l'**adéquation de
l'objet** de l'association à la plateforme, qui reste entièrement du ressort de l'examen manuel par
l'opérateur.

**Suivi des travaux restants.** Les éléments ci-dessus qui restent à réaliser sont suivis dans le
référentiel interne de gestion de projet aux références suivantes.

| Travail restant | Lien de suivi |
|---|---|
| Surveillance des opérations atypiques et déclaration de soupçon *(épique E5)* | [1216210853624511](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624511) · [1216210853624512](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624512) · [1216210853624513](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624513) · [1216210853624514](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624514) |
| Conservation des pièces justificatives et rapport annuel *(épique E6)* | [1216210853624518](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624518) · [1216210853624517](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624517) · [1216210853624520](https://app.asana.com/1/1213718564226627/project/1213723193546726/task/1216210853624520) |
| Correspondance exacte du numéro SIREN sur l'enregistrement retenu, par symétrie avec la voie du numéro RNA | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Contrainte d'unicité du numéro SIREN au niveau du schéma de base de données | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Contrainte d'unicité du numéro RNA au niveau du schéma de base de données, et refus d'une inscription par numéro RNA lorsqu'un dossier identifié par numéro SIREN porte déjà la même association | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Nouvelle consultation, par le curateur, des dossiers instruits avant la correction du 26 novembre 2026 | *Aucune tâche de suivi identifiée dans le référentiel de projet* |
| Reconsultation périodique programmée des registres publics | *Aucune tâche de suivi identifiée dans le référentiel de projet* |

## 7. Situation de ce contrôle dans le dispositif d'ensemble

| Responsabilité du dispositif | État au 13 août 2026 |
|---|---|
| 1 — Désignation des responsables et cloisonnement des accès | Partiellement réalisé — rôle et espace de travail du responsable de la conformité livrés ; désignation formelle et référentiel de déclaration TRACFIN, actes hors plateforme, en cours |
| 2 — Classification des risques et procédures écrites | Partiellement réalisé — infrastructure livrée ; document de classification à approuver par l'organe compétent |
| **3 — Entrée en relation et vérification de l'association** | **Plusieurs contrôles réalisés : verrou de vérification avant ouverture de collecte, présent contrôle des registres publics, contrôle de périmètre loi 1901, identification des bénéficiaires effectifs. La surveillance périodique et la révision des dossiers existants restent à compléter.** |
| 4 — Gel des avoirs | Substantiellement réalisé — registre, contrôles à l'entrée en relation et au don, journal immuable, alertes et traitement livrés ; re-filtrage périodique automatique, formalisation de la procédure de notification à la DG Trésor et purge à cinq ans restent à livrer |
| 5 — Surveillance des opérations atypiques et déclaration | Planifié |
| 6 — Conservation des documents et rapport annuel | Planifié |

## 8. Éléments de traçabilité

Le contrôle est enregistré dans l'historique des modifications du logiciel, sur la ligne de
développement dédiée au dispositif LCB-FT (`app-legal-lcb-ft`). Il comprend l'extension du service
de vérification des registres, les migrations de base de données correspondantes — **V54**
(représentants et statut d'activité au RNA) et **V55** (catégorie juridique INSEE) — et les
contrôles automatisés décrits au point 5. L'affranchissement du numéro SIREN comme préalable, le
repli sur le Journal officiel et l'ordre de recherche des avis sont intégralement applicatifs et
n'ont requis aucune migration.

Le caractère informatif du contrôle, l'exception que constitue le verdict de périmètre et l'absence
de déclenchement automatique sont documentés directement dans le code du service concerné, afin
qu'une évolution ultérieure ne puisse pas les remettre en cause par inadvertance.

---

*Document établi le 7 août 2026, état arrêté au 13 août 2026, complété le 21 août 2026 (point 4.2 bis — entrée par un numéro SIREN auto-déclaré) et le 26 novembre 2026 (point 4.2 quater — lecture du numéro RNA corrigée, numéro RNA retrouvé à la création de compte, unicité du numéro RNA), le 8 décembre 2026 (point 4.2 quinquies — numéro SIREN ajouté depuis le profil) et le 9 décembre 2026 (point 4.2 quinquies — numéro SIREN d'une association identifiée par ce numéro, repli de la facturation sur le numéro SIREN de la consultation des registres). Une fiche de même nature est produite
pour chaque contrôle du dispositif LCB-FT au fur et à mesure de sa réalisation.*
