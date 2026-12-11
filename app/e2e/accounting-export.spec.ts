import { test, expect, BrowserContext, Page, Request, Route } from '@playwright/test';
import type { AccountingEntriesDto, AccountingSummaryDto, ExportProfileDto } from '@/types/accounting';
import type { AssociationProfileDto } from '@/types/association';
import type { CampaignDto, CampaignSummaryDto } from '@/types/campaign';
import type { LegalAcceptanceStateDto, LegalDocumentType } from '@/types/legal';
import type { Page as SpringPage, PayoutDto, PayoutProofDto, PayoutSummaryDto } from '@/types/payment';
import type { PaymentStatusResponse } from '@/types/paymentProvider';

/**
 * Accounting export (« Comptabilité » page, accounting-export sprint EXP-14): guided first export to BasiCompta,
 * one-click export « depuis votre dernier export », export window with a campaign, custom format editor, shortcut
 * « Exporter cette campagne » from a campaign's payments journal, and a payment proof added from the Données tab.
 *
 * The API is simulated with `page.route` over an in-memory backend that records every call (method, path, query,
 * body). Response bodies are checked against the front's DTO types (`satisfies`, type-only imports). Any API path the fake backend
 * does not know answers 404 and is reported, so a screen calling an unexpected endpoint fails the test.
 */

/** API origin of `npm run dev` (`NEXT_PUBLIC_API_URL`, https) — matched on host and port, whatever the scheme. */
const API = /^https?:\/\/localhost:8080\/api\//;
const APP_ORIGIN = 'https://localhost:3000';
const ACCOUNTING = '/api/association/accounting';

const CAMPAIGN_ID = 'c0a8b0e2-5f0e-4d6b-9a52-6c1d2f8e1a01';
const OTHER_CAMPAIGN_ID = 'c0a8b0e2-5f0e-4d6b-9a52-6c1d2f8e1a02';
const ASSOCIATION_ID = 'a5d0c3f1-2b7e-4c9a-8e41-0f6b5d2c7e10';
const PAYOUT_ID = 'b7e1d2c3-4a5f-4e6d-8c9b-0a1f2e3d4c50';
const DONATION_ID = 'd1c2b3a4-5e6f-4a7b-8c9d-0e1f2a3b4c60';

const assoUser = {
  id: 'e2e-asso-accounting',
  email: 'tresorier@example.com',
  role: 'ASSOCIATION',
  displayName: 'Les Amis du Jardin',
  provider: 'EMAIL',
  emailVerified: true,
  createdAt: '2026-01-01T00:00:00Z',
};

const associationProfile = {
  id: ASSOCIATION_ID, name: 'Les Amis du Jardin', identifier: 'W751234567', city: 'Paris', postalCode: '75011',
  contactName: null, description: null, siren: null, creationYear: 2010, contactEmail: null, phone: null,
  verificationStatus: 'VERIFIED', verificationRejectionReason: null, widgetToken: null,
  widgetDestinationCampaignId: null, widgetAllowedOrigin: null, addressLine1: null, legalObject: null,
  signerName: null, signerRole: null, landingTheme: 'DEFAULT', landingLogo: null, gtmContainerId: null,
} satisfies AssociationProfileDto;

/** `GET /api/association/campaigns` (CampaignSummaryDto[]): the campaign select of the card and of the window. */
const campaignSummaries = [
  {
    id: CAMPAIGN_ID, name: 'Jardin partagé', emoji: '🌱', description: null, goal: 1000, raised: 70, status: 'LIVE',
    startDate: null, endDate: null, milestoneCount: 0, coverImage: null, createdAt: '2026-10-01T00:00:00Z',
    updatedAt: '2026-10-01T00:00:00Z',
  },
  {
    id: OTHER_CAMPAIGN_ID, name: 'Ruches urbaines', emoji: '🐝', description: null, goal: 500, raised: 40, status: 'LIVE',
    startDate: null, endDate: null, milestoneCount: 0, coverImage: null, createdAt: '2026-10-05T00:00:00Z',
    updatedAt: '2026-10-05T00:00:00Z',
  },
] satisfies CampaignSummaryDto[];

/** `GET /api/association/campaigns/{id}` (CampaignDto), as in `funds-availability.spec.ts`. */
const campaign = {
  id: CAMPAIGN_ID, name: 'Jardin partagé', emoji: '🌱', description: 'desc', goal: 1000, raised: 70, status: 'LIVE',
  startDate: null, endDate: null, milestones: [], budgetSections: [], category: null, actionPlace: null, reason: null,
  impactGoals: null, coverImage: null, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z',
} satisfies CampaignDto;

/** A confirmed payout (PayoutDto) of the campaign, without proof. */
const confirmedPayout = {
  id: PAYOUT_ID, campaignId: CAMPAIGN_ID, payeeId: 'payee-1', payeeName: 'Graines & Co', payeeIbanId: 'iban-1',
  ibanValue: 'FR76 3000 6000 0112 3456 7890 189', amount: 120, kind: 'EXPENSE', typeCode: '606-mat',
  publicRef: '9f1e2d3c-4b5a-4968-8776-655443322110', label: 'Achat de graines', status: 'CONFIRMED',
  createdAt: '2026-11-10T09:00:00Z', confirmedAt: '2026-11-10T09:05:00Z', onchainJobId: null, bridgeStatus: null,
  bridgeLastErrorCode: null, bridgeCheckoutUrl: null, bridgePaymentTransactionId: null, proof: null,
} satisfies PayoutDto;

/** One recorded API call. */
interface ApiCall {
  method: string;
  path: string;
  query: URLSearchParams;
  /** Parsed JSON body, null when none or not JSON. */
  json: unknown;
  request: Request;
}

/** In-memory backend: summary counters, custom formats, export history, recorded calls. */
interface FakeBackend {
  hasExports: boolean;
  totalCount: number;
  newIn: number;
  newOut: number;
  lastBaselineExport: AccountingSummaryDto['lastBaselineExport'];
  profiles: ExportProfileDto[];
  payoutProof: PayoutProofDto | null;
  calls: ApiCall[];
  unexpected: string[];
}

/** A backend for an association that never exported (12 operations: 9 donations, 3 payouts). */
function neverExported(): FakeBackend {
  return {
    hasExports: false, totalCount: 12, newIn: 9, newOut: 3, lastBaselineExport: null, profiles: [], payoutProof: null,
    calls: [], unexpected: [],
  };
}

/** A backend for an association that exported on 4 November 2026 and has 5 new operations since (3 donations, 2 payouts). */
function exportedBefore(): FakeBackend {
  return {
    hasExports: true, totalCount: 12, newIn: 3, newOut: 2,
    lastBaselineExport: { id: 'e0000000-0000-4000-8000-000000000001', createdAt: '2026-11-04T09:12:00Z', operationCount: 7, formatName: 'BasiCompta', fileName: 'basicompta-2026-11-04.xlsx' },
    profiles: [], payoutProof: null, calls: [], unexpected: [],
  };
}

const corsHeaders = {
  'access-control-allow-origin': APP_ORIGIN,
  'access-control-allow-credentials': 'true',
};

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({ status, contentType: 'application/json', headers: corsHeaders, body: JSON.stringify(body) });

/** `GET …/summary` (AccountingSummaryDto) from the backend state. */
function summaryOf(b: FakeBackend): AccountingSummaryDto {
  const newCount = b.newIn + b.newOut;
  return {
    newCount, newIn: b.newIn, newOut: b.newOut, lastBaselineExport: b.lastBaselineExport, hasExports: b.hasExports,
    totalCount: b.totalCount, firstOperationDate: '2026-10-02', firstOperationDateByCampaign: { [CAMPAIGN_ID]: '2026-10-02' },
    basicomptaRowsPerFile: 898,
  };
}

/** Rows of `GET …/entries` (AccountingEntryDto): one donation, one confirmed payout carrying the stored proof. */
function entriesOf(b: FakeBackend, type: string | null): AccountingEntriesDto {
  const donation: AccountingEntriesDto['items'][number] = {
    kind: 'DONATION', direction: 'IN', id: DONATION_ID, publicRef: '1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d',
    date: '2026-11-12', paymentDate: '2026-11-19', confirmedAt: '2026-11-12T10:00:00Z', label: 'Don', who: 'Marie Dupont', receipt: '2026-0001',
    campaignId: CAMPAIGN_ID, campaignName: 'Jardin partagé', code: '7541', accountLabel: 'Dons manuels',
    category: 'Dons', amount: 50, proof: null, isNew: !b.hasExports,
  };
  const payout: AccountingEntriesDto['items'][number] = {
    kind: 'PAYOUT', direction: 'OUT', id: PAYOUT_ID, publicRef: confirmedPayout.publicRef, date: '2026-11-10',
    paymentDate: '2026-11-10',
    confirmedAt: confirmedPayout.confirmedAt, label: confirmedPayout.label, who: confirmedPayout.payeeName,
    receipt: null, campaignId: CAMPAIGN_ID, campaignName: 'Jardin partagé', code: '606',
    accountLabel: 'Achats non stockés de matière et fournitures', category: 'Matières / fournitures',
    amount: confirmedPayout.amount, proof: b.payoutProof, isNew: !b.hasExports,
  };
  const items = [donation, payout].filter((e) => !type || type === 'ALL' || e.direction === type);
  return { items, total: items.length, counts: { ALL: 2, IN: 1, OUT: 1 } };
}

/** Answer of `POST …/exports`: file bytes, `Content-Disposition` and the exposed export headers. */
function exportFile(route: Route, fileName: string, operationCount: number) {
  return route.fulfill({
    status: 200,
    contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    headers: {
      ...corsHeaders,
      'access-control-expose-headers': 'Content-Disposition, X-Export-Id, X-Operation-Count',
      'content-disposition': `attachment; filename="${fileName}"; filename*=UTF-8''${encodeURIComponent(fileName)}`,
      'x-export-id': 'e0000000-0000-4000-8000-000000000099',
      'x-operation-count': String(operationCount),
    },
    body: Buffer.from('PK\u0003\u0004 e2e fake export'),
  });
}

/** Routes every API call of the pages under test to the fake backend. */
async function mockApi(page: Page, b: FakeBackend) {
  await page.route(API, async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    const method = request.method();
    if (method === 'OPTIONS') {
      return route.fulfill({
        status: 204,
        headers: {
          ...corsHeaders,
          'access-control-allow-methods': 'GET, POST, PUT, PATCH, DELETE, OPTIONS',
          'access-control-allow-headers': request.headers()['access-control-request-headers'] ?? '*',
        },
      });
    }
    let body: unknown = null;
    try { body = request.postDataJSON(); } catch { body = null; }
    b.calls.push({ method, path, query: url.searchParams, json: body, request });

    // ── Session and dashboard shell ──
    if (path === '/api/auth/refresh') {
      return json(route, { accessToken: 'test-access-token', refreshToken: 'test-refresh-token', user: assoUser });
    }
    if (path === '/api/auth/me') return json(route, assoUser);
    if (path.startsWith('/api/association/legal-acceptance/')) {
      return json(route, {
        documentType: path.split('/').pop() as LegalDocumentType, currentVersion: '1.0', accepted: true,
      } satisfies LegalAcceptanceStateDto);
    }
    if (path === '/api/association/payment/status') {
      return json(route, {
        provider: 'HELLOASSO', status: 'COMPLETED', actionUrl: null, warnings: [], helloasso: null,
      } satisfies PaymentStatusResponse);
    }
    if (path === '/api/association/me') return json(route, associationProfile);
    if (path === '/api/association/campaigns') return json(route, campaignSummaries);

    // ── Accounting ──
    if (path === `${ACCOUNTING}/summary`) return json(route, summaryOf(b));
    if (path === `${ACCOUNTING}/entries`) return json(route, entriesOf(b, url.searchParams.get('type')));
    if (path === `${ACCOUNTING}/chart`) return json(route, { bars: [] });
    if (path === `${ACCOUNTING}/export-profiles` && method === 'GET') return json(route, b.profiles);
    if (path === `${ACCOUNTING}/export-profiles` && method === 'POST') {
      const request = body as Omit<ExportProfileDto, 'id' | 'createdAt' | 'updatedAt' | 'version'>;
      const now = new Date().toISOString();
      const created: ExportProfileDto = {
        id: `f0000000-0000-4000-8000-00000000000${b.profiles.length + 1}`, ...request, createdAt: now, updatedAt: now,
        version: 0,
      };
      b.profiles = [...b.profiles, created];
      return json(route, created, 201);
    }
    if (path.startsWith(`${ACCOUNTING}/export-profiles/`) && method === 'PUT') {
      const id = path.split('/').pop();
      const existing = b.profiles.find((p) => p.id === id)!;
      const request = body as Partial<ExportProfileDto>;
      // Optimistic locking, like the API: a stale version is refused.
      if (request.version !== existing.version) return json(route, { code: 'EXPORT_PROFILE_CONFLICT' }, 409);
      const updated: ExportProfileDto = {
        ...existing, ...request, updatedAt: new Date().toISOString(), version: existing.version + 1,
      };
      b.profiles = b.profiles.map((p) => (p.id === id ? updated : p));
      return json(route, updated);
    }
    if (path === `${ACCOUNTING}/exports/preview`) {
      const count = url.searchParams.get('type') === 'OUT' ? 3 : url.searchParams.get('period') === 'SINCE' ? b.newIn + b.newOut : b.totalCount;
      return json(route, { count, fileCount: count > 0 ? 1 : 0 });
    }
    if (path === `${ACCOUNTING}/exports` && method === 'POST') {
      const request = body as { format: string; baseline: boolean; type: string; period: string };
      const count = request.type === 'OUT' ? 3 : request.period === 'SINCE' ? b.newIn + b.newOut : b.totalCount;
      if (request.baseline || !b.hasExports) {
        b.lastBaselineExport = { id: 'e0000000-0000-4000-8000-000000000099', createdAt: new Date().toISOString(), operationCount: count, formatName: 'BasiCompta', fileName: 'basicompta.xlsx' };
        b.newIn = 0;
        b.newOut = 0;
      }
      b.hasExports = true;
      const fileName = request.format === 'basicompta' ? 'basicompta-2026-11.xlsx' : 'export-2026-11.csv';
      return exportFile(route, fileName, count);
    }

    // ── Campaign page, payments tab (as in funds-availability.spec.ts) ──
    if (path === `/api/association/campaigns/${CAMPAIGN_ID}`) return json(route, campaign);
    if (path === `/api/association/campaigns/${CAMPAIGN_ID}/funds` || path === `/api/association/campaigns/${CAMPAIGN_ID}/funds/refresh`) {
      return json(route, {
        provider: 'HELLOASSO', raised: 70, atProvider: 0, payoutPreparing: 0, inTransit: 0, available: 70, withdrawn: 0,
        paidOut: 120, pendingPayouts: 0, disbursable: 70, cashOuts: [], manualReleases: [],
        lastSyncAt: new Date().toISOString(), syncError: false, syncErrorCode: null, nextRefreshAvailableAt: null,
      });
    }
    if (path === '/api/association/payees') return json(route, []);
    if (path === `/api/campaigns/${CAMPAIGN_ID}/donors`) {
      return json(route, { content: [], totalElements: 0, totalPages: 0, number: 0, size: 12, first: true, last: true });
    }
    if (path === `/api/campaigns/${CAMPAIGN_ID}/payments` && method === 'GET') {
      return json(route, {
        content: [confirmedPayout], totalElements: 1, totalPages: 1, number: 0, size: 200, first: true, last: true,
      } satisfies SpringPage<PayoutDto>);
    }
    if (path === `/api/campaigns/${CAMPAIGN_ID}/payments/summary`) {
      return json(route, {
        confirmedAmount: 120, confirmedCount: 1, pendingAmount: 0, txTotal: 1, txConfirmed: 1, availableBalance: 70,
        paymentsEnabled: true,
      } satisfies PayoutSummaryDto);
    }
    if (path === `/api/campaigns/${CAMPAIGN_ID}/payments/${PAYOUT_ID}/proof` && method === 'PUT') {
      b.payoutProof = { date: '2026-11-08', reference: 'FAC-2026-0187', fileName: 'facture-graines.pdf', hasFile: true };
      return json(route, { ...confirmedPayout, proof: b.payoutProof } satisfies PayoutDto);
    }

    b.unexpected.push(`${method} ${path}`);
    return json(route, { status: 404, title: 'Not Found' }, 404);
  });
}

async function setAuthCookies(context: BrowserContext) {
  await context.addCookies([
    { name: 'auth-session', value: JSON.stringify({ userId: assoUser.id, role: 'ASSOCIATION' }), domain: 'localhost', path: '/' },
    { name: 'cl-refresh', value: 'e2e-refresh-token', domain: 'localhost', path: '/' },
  ]);
}

/** Opens the accounting page and waits for the action banner to leave its loading state. */
async function openAccounting(page: Page, context: BrowserContext, b: FakeBackend, state: string) {
  await setAuthCookies(context);
  await mockApi(page, b);
  await page.goto('/fr/dashboard/association/accounting');
  // First hit compiles the route in dev mode.
  await expect(page.getByTestId('accounting-hero')).toHaveAttribute('data-state', state, { timeout: 60_000 });
}

/** Calls recorded for a method and path. */
const callsTo = (b: FakeBackend, method: string, path: string) =>
  b.calls.filter((c) => c.method === method && c.path === path);

/** The last `POST …/exports` body. */
const lastExportBody = (b: FakeBackend) => callsTo(b, 'POST', `${ACCOUNTING}/exports`).at(-1)?.json;

test.describe('Accounting export', () => {
  test.describe.configure({ timeout: 120_000 });

  test('first export to BasiCompta: guided steps, reference export of every operation', async ({ page, context }) => {
    const b = neverExported();
    await openAccounting(page, context, b, 'first');
    const hero = page.getByTestId('accounting-hero');

    const exportButton = hero.getByRole('button', { name: /Exporter 12 opérations/ });
    await expect(exportButton).toBeDisabled();
    const basicompta = hero.getByRole('button', { name: /importe dans BasiCompta/ });
    await basicompta.click();
    await expect(basicompta).toHaveAttribute('aria-pressed', 'true');
    await expect(hero.getByText(/relevés bancaires dans BasiCompta/)).toBeVisible();

    const download = page.waitForEvent('download');
    await exportButton.click();
    expect((await download).suggestedFilename()).toBe('basicompta-2026-11.xlsx');

    expect(lastExportBody(b)).toEqual({
      format: 'basicompta', type: 'BOTH', campaignId: null, period: 'ALL', from: null, to: null,
      withProofs: false, baseline: true,
    });
    await expect(page.getByText(/Export prêt : 12 opérations\. La prochaine fois, un clic suffira\./)).toBeVisible();
    await expect(hero).toHaveAttribute('data-state', 'uptodate');
    expect(b.unexpected).toEqual([]);
  });

  test('one-click export « depuis votre dernier export »: SINCE, both directions, reference export', async ({ page, context }) => {
    const b = exportedBefore();
    await openAccounting(page, context, b, 'new');
    const hero = page.getByTestId('accounting-hero');
    await expect(hero.getByRole('heading', { name: /5 nouvelles opérations depuis votre dernier export/ })).toBeVisible();

    const download = page.waitForEvent('download');
    await hero.getByRole('button', { name: /Exporter pour BasiCompta/ }).click();
    expect((await download).suggestedFilename()).toBe('basicompta-2026-11.xlsx');

    expect(lastExportBody(b)).toEqual({
      format: 'basicompta', type: 'BOTH', campaignId: null, period: 'SINCE', from: null, to: null,
      withProofs: false, baseline: true,
    });
    await expect(page.getByText(/Export prêt : 5 opérations\./)).toBeVisible();
    await expect(hero).toHaveAttribute('data-state', 'uptodate');
    expect(b.unexpected).toEqual([]);
  });

  test('export window with a campaign selected: not a reference export', async ({ page, context }) => {
    const b = exportedBefore();
    await openAccounting(page, context, b, 'new');
    const hero = page.getByTestId('accounting-hero');

    await hero.getByRole('button', { name: /Changer de format/ }).click();
    await hero.getByRole('menuitem', { name: /Choisir une campagne, une période ou un format/ }).click();
    const dialog = page.getByRole('dialog', { name: 'Exporter mes opérations' });
    await expect(dialog).toBeVisible();

    // Opened on « depuis votre dernier export », both directions, every campaign: a reference export.
    const period = dialog.getByRole('combobox', { name: 'Période' });
    await expect(period).toHaveValue('SINCE');
    await expect.poll(() => callsTo(b, 'GET', `${ACCOUNTING}/exports/preview`).at(-1)?.query.get('baseline')).toBe('true');

    await dialog.getByRole('combobox', { name: 'Campagne' }).selectOption(CAMPAIGN_ID);
    await expect.poll(() => {
      const query = callsTo(b, 'GET', `${ACCOUNTING}/exports/preview`).at(-1)?.query;
      return query ? `${query.get('campaignId')}|${query.get('period')}|${query.get('baseline')}` : null;
    }).toBe(`${CAMPAIGN_ID}|SINCE|false`);
    await expect(dialog.getByRole('button', { name: /Exporter 5 opérations/ })).toBeEnabled();

    const download = page.waitForEvent('download');
    await dialog.getByRole('button', { name: /Exporter 5 opérations/ }).click();
    expect((await download).suggestedFilename()).toBe('basicompta-2026-11.xlsx');

    expect(lastExportBody(b)).toEqual({
      format: 'basicompta', type: 'BOTH', campaignId: CAMPAIGN_ID, period: 'SINCE', from: null, to: null,
      withProofs: false, baseline: false,
    });
    await expect(dialog).toBeHidden();
    await expect(page.getByText(/Export prêt : 5 opérations\./)).toBeVisible();
    expect(b.unexpected).toEqual([]);
  });

  test('custom format editor: create a CSV format, then switch it to Excel', async ({ page, context }) => {
    const b = exportedBefore();
    await openAccounting(page, context, b, 'new');
    const hero = page.getByTestId('accounting-hero');
    await hero.getByRole('button', { name: /Changer de format/ }).click();
    await hero.getByRole('menuitem', { name: /Choisir une campagne, une période ou un format/ }).click();
    const exportDialog = page.getByRole('dialog', { name: 'Exporter mes opérations' });
    await expect(exportDialog.getByRole('radio', { name: /BasiCompta/ })).toBeChecked();

    await exportDialog.getByRole('button', { name: /Créer mon format/ }).click();
    const editor = page.getByRole('dialog', { name: 'Créer mon format' });
    await expect(editor).toBeVisible();
    await expect(editor.getByRole('radio', { name: 'Expert-comptable' })).toHaveAttribute('aria-checked', 'true');

    await editor.getByRole('textbox', { name: 'Nom du format' }).fill('Mon cabinet');
    await editor.getByRole('radio', { name: 'CSV', exact: true }).click();
    await editor.getByRole('radio', { name: ',', exact: true }).click();
    await expect(editor.getByText('mon-cabinet-', { exact: false })).toContainText('.csv');
    await editor.getByRole('button', { name: 'Créer mon format', exact: true }).click();

    await expect(editor).toBeHidden();
    const created = callsTo(b, 'POST', `${ACCOUNTING}/export-profiles`).at(-1)?.json as {
      name: string; fileType: string; separator: string | null; columns: { field: string; header: string }[];
    };
    expect(created.name).toBe('Mon cabinet');
    expect(created.fileType).toBe('CSV');
    expect(created.separator).toBe(',');
    expect(created.columns.map((c) => c.field)).toEqual(['date', 'code', 'accountLabel', 'cat', 'label', 'camp', 'outAmt', 'inAmt']);
    expect(created.columns.map((c) => c.header)).toEqual([
      'Date', 'Compte', 'Libellé du compte', 'Catégorie', 'Libellé', 'Analytique', 'Débit', 'Crédit',
    ]);
    await expect(page.getByText('Format « Mon cabinet » créé : il vous attend à chaque export.')).toBeVisible();

    // The new format is selected in the window, and the counter is asked for it (bare profile id).
    const profileId = b.profiles[0].id;
    await expect(exportDialog.getByRole('radio', { name: /Mon cabinet/ })).toBeChecked();
    await expect.poll(() => callsTo(b, 'GET', `${ACCOUNTING}/exports/preview`).at(-1)?.query.get('format')).toBe(profileId);

    // Edit it into an Excel format: the separator is no longer sent.
    await exportDialog.getByRole('button', { name: 'Modifier le format « Mon cabinet »' }).click();
    const edit = page.getByRole('dialog', { name: 'Modifier « Mon cabinet »' });
    await expect(edit.getByRole('radio', { name: ',', exact: true })).toHaveAttribute('aria-checked', 'true');
    await edit.getByRole('radio', { name: 'Excel', exact: true }).click();
    await expect(edit.getByRole('radio', { name: ',', exact: true })).toHaveCount(0);
    await edit.getByRole('button', { name: 'Enregistrer', exact: true }).click();
    await expect(edit).toBeHidden();

    const updated = callsTo(b, 'PUT', `${ACCOUNTING}/export-profiles/${profileId}`).at(-1)?.json as {
      name: string; fileType: string; separator: string | null; columns: unknown[];
    };
    expect(updated).toMatchObject({ name: 'Mon cabinet', fileType: 'XLSX', separator: null });
    expect(updated.columns).toHaveLength(8);
    expect(b.unexpected).toEqual([]);
  });

  test('« Exporter cette campagne » from the payments journal: preset on the campaign, its expenses, every date', async ({ page, context }) => {
    const b = exportedBefore();
    await setAuthCookies(context);
    await mockApi(page, b);
    await page.goto(`/fr/dashboard/association/campaigns/${CAMPAIGN_ID}?tab=payments`);
    const shortcut = page.getByRole('button', { name: '⬇ Exporter cette campagne' });
    await expect(shortcut).toBeVisible({ timeout: 60_000 });
    await expect(page.getByRole('row').filter({ hasText: 'Graines & Co' })).toBeVisible();
    // Nothing accounting-related is loaded by a mere visit of the tab.
    expect(b.calls.filter((c) => c.path.startsWith(ACCOUNTING))).toEqual([]);

    const before = b.calls.length;
    await shortcut.click();
    const dialog = page.getByRole('dialog', { name: 'Exporter mes opérations' });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('combobox', { name: 'Campagne' })).toHaveValue(CAMPAIGN_ID);
    await expect(dialog.getByRole('button', { name: 'Dépenses', exact: true })).toHaveAttribute('aria-pressed', 'true');
    await expect(dialog.getByRole('combobox', { name: 'Période' })).toHaveValue('ALL');

    // Opening the window loads summary, formats, association and campaigns, then counts (EXP-12).
    const opened = () => b.calls.slice(before).map((c) => `${c.method} ${c.path}`);
    await expect.poll(() => opened().includes(`GET ${ACCOUNTING}/exports/preview`)).toBe(true);
    const sequence = opened();
    expect(sequence).toEqual(expect.arrayContaining([
      `GET ${ACCOUNTING}/summary`, `GET ${ACCOUNTING}/export-profiles`, 'GET /api/association/me',
      'GET /api/association/campaigns',
    ]));
    const firstPreview = sequence.indexOf(`GET ${ACCOUNTING}/exports/preview`);
    for (const load of [`GET ${ACCOUNTING}/summary`, `GET ${ACCOUNTING}/export-profiles`, 'GET /api/association/me']) {
      expect(sequence.indexOf(load)).toBeLessThan(firstPreview);
    }
    const preview = callsTo(b, 'GET', `${ACCOUNTING}/exports/preview`)[0].query;
    expect(Object.fromEntries(preview)).toMatchObject({
      format: 'basicompta', type: 'OUT', campaignId: CAMPAIGN_ID, period: 'ALL', withProofs: 'false', baseline: 'false',
    });

    const exportButton = dialog.getByRole('button', { name: /Exporter 3 opérations/ });
    await expect(exportButton).toBeEnabled();
    const download = page.waitForEvent('download');
    await exportButton.click();
    expect((await download).suggestedFilename()).toBe('basicompta-2026-11.xlsx');
    expect(lastExportBody(b)).toEqual({
      format: 'basicompta', type: 'OUT', campaignId: CAMPAIGN_ID, period: 'ALL', from: null, to: null,
      withProofs: false, baseline: false,
    });
    await expect(dialog).toBeHidden();
    await expect(page.getByText(/Export prêt : 3 opérations\./)).toBeVisible();
    expect(b.unexpected).toEqual([]);
  });

  test('payment proof added from the Données tab: multipart PUT, row updated', async ({ page, context }) => {
    const b = exportedBefore();
    await openAccounting(page, context, b, 'new');

    await page.getByRole('tab', { name: 'Données' }).click();
    const row = page.getByRole('row').filter({ hasText: 'Graines & Co' });
    await expect(row).toBeVisible();
    await row.hover();
    await row.getByRole('button', { name: 'Ajouter un justificatif (facultatif)' }).click();

    const dialog = page.getByRole('dialog', { name: 'Justificatif' });
    await expect(dialog).toBeVisible();
    await dialog.getByLabel(/Date du justificatif/).fill('2026-11-08');
    await dialog.getByLabel(/Référence/).fill('FAC-2026-0187');
    await dialog.getByTestId('proof-file-input').setInputFiles({
      name: 'facture-graines.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n% e2e proof\n'),
    });
    await expect(dialog.getByTestId('proof-file-line')).toContainText('facture-graines.pdf');
    await dialog.getByRole('button', { name: 'Enregistrer', exact: true }).click();

    await expect(dialog).toBeHidden();
    const put = callsTo(b, 'PUT', `/api/campaigns/${CAMPAIGN_ID}/payments/${PAYOUT_ID}/proof`).at(-1)!;
    expect(put.request.headers()['content-type']).toMatch(/^multipart\/form-data; boundary=/);
    const multipart = put.request.postDataBuffer()!.toString('latin1');
    expect(multipart).toMatch(/name="date"\r\n\r\n2026-11-08\r\n/);
    expect(multipart).toMatch(/name="reference"\r\n\r\nFAC-2026-0187\r\n/);
    expect(multipart).toContain('name="file"; filename="facture-graines.pdf"');
    expect(multipart).toContain('Content-Type: application/pdf');

    await expect(page.getByText('Justificatif enregistré')).toBeVisible();
    await expect(row.getByRole('button', { name: 'Justificatif FAC-2026-0187' })).toBeVisible();
    expect(b.unexpected).toEqual([]);
  });
});
