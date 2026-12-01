-- Accounting-export sprint, EXP-1. Schema only: no existing row is updated (there is no donation nor payout in
-- production; the dev database was realigned by hand on 2026-11-27).

-- 1. Donations are booked to 7541 « Dons manuels » (règlement ANC 2018-06). Donors are natural persons (contrat type
--    donateur), so 7542 « Mécénats » is never produced. Mirrored on Donation.typeCode.
ALTER TABLE donations ALTER COLUMN type_code SET DEFAULT '7541';

-- 2. Opaque public reference of a payout, the « N° d'opération » of accounting exports. Minted by the application at
--    creation (Payout.publicRef); older payouts keep NULL, which a UNIQUE index leaves unconstrained.
ALTER TABLE payouts ADD COLUMN public_ref UUID;
CREATE UNIQUE INDEX uq_payouts_public_ref ON payouts (public_ref) WHERE public_ref IS NOT NULL;

-- 3. Reference table of accounting categories. MAINTAINED BY HAND IN SQL: no screen, the application never writes
--    it. An operation's account is the part of its type_code before '-' ('606-mat' -> 606, '7541' -> 7541); the row
--    whose code is the longest prefix of that account gives the official label (« Libellé du compte ») and the
--    category (category_label, else official_label) — see AccountingCategoryResolver.
--
--    Official labels, as written in the texts in force on 1 January 2026 (anc.gouv.fr):
--    - PCG: règlement ANC 2014-03, version consolidée au 1er janvier 2026, plan de comptes art. 1121-1 (pp. 142-148).
--      Reflects ANC 2022-06 (671 and 675 no longer exist, 658 renamed).
--    - ANC 2018-06: recueil « Secteur non lucratif », version au 1er janvier 2026, art. 320-2 (comptes spécifiques
--      des associations, which override the PCG account of the same number: 652, 653, 657, 68, 689, 754, 755, 756),
--      as amended by ANC 2023-03 (652 created, 675 deleted).
--    category_label = the plain label of the payment form presets (screen and exported « Catégorie »), and « Dons »
--    for donations.
CREATE TABLE accounting_categories (
    code           VARCHAR(10)  PRIMARY KEY,
    official_label VARCHAR(255) NOT NULL,
    category_label VARCHAR(100),
    source         VARCHAR(50)  NOT NULL
);

INSERT INTO accounting_categories (code, official_label, category_label, source) VALUES
    ('60',   'Achats (sauf 603)', NULL, 'PCG art. 1121-1'),
    ('601',  'Achats stockés - Matières premières et fournitures', NULL, 'PCG art. 1121-1'),
    ('602',  'Achats stockés - Autres approvisionnements', NULL, 'PCG art. 1121-1'),
    ('604',  'Achats d''études et prestations de services', 'Prestations de services', 'PCG art. 1121-1'),
    ('606',  'Achats non stockés de matière et fournitures', 'Matières / fournitures', 'PCG art. 1121-1'),
    ('607',  'Achats de marchandises', NULL, 'PCG art. 1121-1'),
    ('61',   'Services extérieurs', NULL, 'PCG art. 1121-1'),
    ('611',  'Sous-traitance générale', NULL, 'PCG art. 1121-1'),
    ('613',  'Locations', 'Location', 'PCG art. 1121-1'),
    ('614',  'Charges locatives et de copropriété', NULL, 'PCG art. 1121-1'),
    ('615',  'Entretien et réparation', 'Entretien / réparations', 'PCG art. 1121-1'),
    ('616',  'Primes d''assurances', NULL, 'PCG art. 1121-1'),
    ('618',  'Divers', NULL, 'PCG art. 1121-1'),
    ('62',   'Autres services extérieurs', NULL, 'PCG art. 1121-1'),
    ('621',  'Personnel extérieur à l''entité', NULL, 'PCG art. 1121-1'),
    ('622',  'Rémunérations d''intermédiaires et honoraires', NULL, 'PCG art. 1121-1'),
    ('623',  'Publicité, publications, relations publiques', 'Communication', 'PCG art. 1121-1'),
    ('624',  'Transports de biens et transports collectifs du personnel', 'Transport de matériel', 'PCG art. 1121-1'),
    ('625',  'Déplacements, missions et réceptions', 'Déplacements', 'PCG art. 1121-1'),
    ('626',  'Frais postaux et de télécommunications', NULL, 'PCG art. 1121-1'),
    ('627',  'Services bancaires et assimilés', NULL, 'PCG art. 1121-1'),
    ('628',  'Divers', 'Frais de gestion', 'PCG art. 1121-1'),
    ('63',   'Impôts, taxes et versements assimilés', NULL, 'PCG art. 1121-1'),
    ('631',  'Impôts, taxes et versements assimilés sur rémunérations (administrations des impôts)', NULL, 'PCG art. 1121-1'),
    ('635',  'Autres impôts, taxes et versements assimilés (administrations des impôts)', NULL, 'PCG art. 1121-1'),
    ('64',   'Charges de personnel', NULL, 'PCG art. 1121-1'),
    ('641',  'Rémunérations du personnel', 'Rémunérations', 'PCG art. 1121-1'),
    ('645',  'Cotisations de sécurité sociale et de prévoyance', 'Charges sociales', 'PCG art. 1121-1'),
    ('646',  'Cotisations sociales personnelles de l''exploitant', NULL, 'PCG art. 1121-1'),
    ('647',  'Autres cotisations sociales', NULL, 'PCG art. 1121-1'),
    ('648',  'Autres charges de personnel', NULL, 'PCG art. 1121-1'),
    ('65',   'Autres charges de gestion courante', NULL, 'PCG art. 1121-1'),
    ('651',  'Redevances pour concessions, brevets, licences, marques, procédés, solutions informatiques, droits et valeurs similaires', NULL, 'PCG art. 1121-1'),
    ('652',  'Valeurs comptables des immobilisations incorporelles et corporelles cédées', NULL, 'ANC 2018-06 art. 320-2'),
    ('653',  'Charges de la générosité du public', NULL, 'ANC 2018-06 art. 320-2'),
    ('654',  'Pertes sur créances irrécouvrables', NULL, 'PCG art. 1121-1'),
    ('657',  'Aides financières', NULL, 'ANC 2018-06 art. 320-2'),
    ('6571', 'Aides financières octroyées', NULL, 'ANC 2018-06 art. 320-2'),
    ('6572', 'Quotes-parts de générosité reversée', NULL, 'ANC 2018-06 art. 320-2'),
    ('658',  'Pénalités et autres charges', NULL, 'PCG art. 1121-1'),
    ('66',   'Charges financières', NULL, 'PCG art. 1121-1'),
    ('661',  'Charges d''intérêts', NULL, 'PCG art. 1121-1'),
    ('67',   'Charges exceptionnelles', NULL, 'PCG art. 1121-1'),
    ('678',  'Autres charges exceptionnelles', NULL, 'PCG art. 1121-1'),
    ('68',   'Dotations aux amortissements, provisions et engagements', NULL, 'ANC 2018-06 art. 320-2'),
    ('681',  'Dotations aux amortissements, aux dépréciations et aux provisions (à inscrire dans les charges d''exploitation)', NULL, 'PCG art. 1121-1'),
    ('689',  'Reports en fonds dédiés', NULL, 'ANC 2018-06 art. 320-2'),
    ('70',   'Ventes de produits fabriqués, prestations de services, marchandises', NULL, 'PCG art. 1121-1'),
    ('74',   'Subventions', NULL, 'PCG art. 1121-1'),
    ('75',   'Autres produits de gestion courante', NULL, 'PCG art. 1121-1'),
    ('754',  'Ressources liées à la générosité du public', NULL, 'ANC 2018-06 art. 320-2'),
    ('7541', 'Dons manuels', 'Dons', 'ANC 2018-06 art. 320-2'),
    ('7542', 'Mécénats', NULL, 'ANC 2018-06 art. 320-2'),
    ('7543', 'Legs, donations et assurances-vie', NULL, 'ANC 2018-06 art. 320-2'),
    ('755',  'Contributions financières', NULL, 'ANC 2018-06 art. 320-2'),
    ('756',  'Cotisations', NULL, 'ANC 2018-06 art. 320-2'),
    ('7561', 'Cotisations sans contrepartie', NULL, 'ANC 2018-06 art. 320-2'),
    ('7562', 'Cotisations avec contrepartie', NULL, 'ANC 2018-06 art. 320-2');
