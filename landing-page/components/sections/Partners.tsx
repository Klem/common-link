import { useTranslations } from 'next-intl';

/** Logo block of a partner card, as before the 17/11/2026 redesign (`.partner-logo`: 56 px high, left-aligned). */
const logoBox = { height: "56px", display: "flex", alignItems: "center", marginBottom: "10px" } as const;
const logoImg = { maxHeight: "56px", maxWidth: "230px", objectFit: "contain", objectPosition: "left center" } as const;

/**
 * Home « Nos partenaires » section: one card per partner, its logo (from `public/partners/`), role and description.
 * The logos were dropped by the 17/11/2026 redesign (text-only cards) and are restored here; BasiCompta was added in
 * December 2026 (CommonLink's accounting export is ready to import into it).
 */
export function Partners() {
  const t = useTranslations('landing.partners');

  const card = { background: "#FFFFFF", border: "1px solid #E6E4F4", borderRadius: "20px", padding: "28px", display: "flex", flexDirection: "column", gap: "8px", textDecoration: "none", color: "#171744" } as const;
  const role = { fontSize: "13px", fontWeight: "700", color: "#1E7F78" } as const;
  const text = { fontSize: "15px", lineHeight: "1.6", color: "#4A4A66" } as const;

  return (
    <section style={{ background: "#FDF8F0", padding: "96px 48px" }}>
      <div style={{ maxWidth: "1240px", margin: "0 auto", display: "flex", flexDirection: "column", gap: "32px" }}>
        <div style={{ display: "flex", flexDirection: "column", gap: "12px", maxWidth: "720px" }}>
          <span style={{ fontSize: "13px", fontWeight: "700", letterSpacing: "1.5px", textTransform: "uppercase", color: "#1E7F78" }}>{t("nosPartenaires")}</span>
          <h2 style={{ margin: "0", fontFamily: "'Nunito Sans', sans-serif", fontWeight: "900", fontSize: "40px" }}>{t("ilsConnaissentLeMonde")}</h2>
          <p style={{ margin: "0", fontSize: "17px", lineHeight: "1.7", color: "#4A4A66" }}>{t("nousAvanconsAvecDes")}</p>
        </div>
        <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(min(100%, 340px), 1fr))", gap: "24px" }}>
          <a href="https://www.ekads.fr/" target="_blank" rel="noopener" style={card}>
            <div style={logoBox}>
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src="/partners/ekads.png" alt={t("ekads")} style={{ ...logoImg, maxHeight: "42px" }} />
            </div>
            <span style={role}>{t("visibiliteEnLigne")}</span>
            <span style={text}>{t("agenceDedieeAuxAssociations")}</span>
          </a>
          <a href="https://www.samson-conseil.org/" target="_blank" rel="noopener" style={card}>
            <div style={logoBox}>
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src="/partners/samson-conseil.png" alt={t("samsonConseilEtFormation")} style={logoImg} />
            </div>
            <span style={role}>{t("structurationEtGouvernance")}</span>
            <span style={text}>{t("cabinetDeConseilEt")}</span>
          </a>
          <a href="https://basicompta.fr/" target="_blank" rel="noopener" style={card}>
            <div style={logoBox}>
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src="/partners/basicompta.png" alt={t("basicompta")} style={logoImg} />
            </div>
            <span style={role}>{t("comptabiliteAssociative")}</span>
            <span style={text}>{t("logicielDeComptabilite")}</span>
          </a>
        </div>
        <p style={{ margin: "0", fontSize: "14px", color: "#4A4A66" }}>{t("nosPartenairesInterviennentNi")}</p>
      </div>
    </section>
  );
}
