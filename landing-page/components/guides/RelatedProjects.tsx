import { getTranslations } from 'next-intl/server';
import { Link } from '@/i18n/navigation';
import { CampaignCard } from '@/components/campaign/CampaignCard';
import { fetchLiveCampaigns } from '@/lib/api/campaigns';
import type { CampaignCause } from '@/lib/causes';

const MAX_CARDS = 3;

/**
 * « Projets à soutenir » block at the end of a guide: up to three live campaigns of the guide's
 * cause (the first live ones when the guide has no cause or none matches), then a link to the
 * projects directory filtered on that cause (`/projets?cause=…`, read by `ProjectsDiscovery`).
 *
 * The cards disappear when no campaign is live (or the API is unreachable: `fetchLiveCampaigns`
 * never throws); the link stays. The fetch is revalidated every 5 minutes, like `/projets`.
 */
export async function RelatedProjects({ cause }: { cause: CampaignCause | null }) {
  const t = await getTranslations('guides');
  const campaigns = await fetchLiveCampaigns();
  const sameCause = cause ? campaigns.filter((c) => c.campaignCategory === cause) : [];
  const shown = (sameCause.length > 0 ? sameCause : campaigns).slice(0, MAX_CARDS);

  return (
    <>
      <h2>{t('projectsTitle')}</h2>
      {shown.length > 0 && (
        <div className="campaigns-grid">
          {shown.map((campaign) => (
            <CampaignCard key={campaign.campaignId} campaign={campaign} />
          ))}
        </div>
      )}
      <p className="guide-projects-link">
        <Link href={cause ? { pathname: '/projets', query: { cause } } : '/projets'} className="legal-link">
          {t('allProjects')}
        </Link>
      </p>
    </>
  );
}
