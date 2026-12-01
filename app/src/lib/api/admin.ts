import api from '@/lib/api';
import type { VerificationStatus } from '@/types/association';
import type {
  AdminVerificationSummaryDto,
  ChangePaymentProviderRequest,
  PaymentProviderPreview,
  AdminVerificationDetailDto,
  BeneficialOwnerDto,
  AddBeneficialOwnerRequest,
  FreezeScreenStatusDto,
  HelloAssoLinkAttemptPage,
  HelloAssoLinkAttemptQuery,
  HelloAssoLinkAttemptStats,
  RegistryPreCheckDto,
  VigilanceMeasuresDto,
} from '@/types/admin';
import type { Page } from '@/types/payment';

/**
 * Lists association dossiers filtered by verification status.
 * `GET /api/admin/verifications?status=PENDING&page=0&size=20`
 */
export const listVerifications = (
  status: VerificationStatus,
  page = 0,
  size = 20,
): Promise<Page<AdminVerificationSummaryDto>> =>
  api
    .get<Page<AdminVerificationSummaryDto>>('/api/admin/verifications', {
      params: { status, page, size },
    })
    .then((r) => r.data);

/**
 * Fetches full dossier for one association.
 * `GET /api/admin/verifications/{associationId}`
 */
export const getVerificationDetail = (associationId: string): Promise<AdminVerificationDetailDto> =>
  api
    .get<AdminVerificationDetailDto>(`/api/admin/verifications/${associationId}`)
    .then((r) => r.data);

/**
 * Approves the association's KYC dossier.
 * `POST /api/admin/verifications/{associationId}/approve` → 204
 * Throws 409 if the dossier is not PENDING.
 */
export const approveVerification = (associationId: string): Promise<void> =>
  api.post(`/api/admin/verifications/${associationId}/approve`).then(() => undefined);

/**
 * Rejects the association's KYC dossier with a mandatory reason.
 * `POST /api/admin/verifications/{associationId}/reject` → 204
 * Throws 409 if not PENDING, 422 if reason is blank or over 1000 chars.
 */
export const rejectVerification = (associationId: string, reason: string): Promise<void> =>
  api
    .post(`/api/admin/verifications/${associationId}/reject`, { reason })
    .then(() => undefined);

/**
 * Fetches the latest persisted registry pre-check without contacting any external registry.
 * `GET /api/admin/verifications/{associationId}/registry-precheck`
 * Returns `null` (HTTP 204) if the association has never been scanned.
 */
export const getRegistryPreCheck = (associationId: string): Promise<RegistryPreCheckDto | null> =>
  api
    .get<RegistryPreCheckDto>(`/api/admin/verifications/${associationId}/registry-precheck`)
    .then((r) => (r.status === 204 ? null : r.data));

/**
 * Runs a fresh registry pre-check scan and persists it (append-only audit trail).
 * `POST /api/admin/verifications/{associationId}/registry-precheck`
 * Informational only — each source degrades gracefully.
 */
export const scanRegistryPreCheck = (associationId: string): Promise<RegistryPreCheckDto> =>
  api
    .post<RegistryPreCheckDto>(`/api/admin/verifications/${associationId}/registry-precheck`)
    .then((r) => r.data);

/**
 * Fetches the vigilance measures applicable to the association's current risk level.
 * `GET /api/admin/verifications/{associationId}/vigilance`
 */
export const getVigilanceMeasures = (associationId: string): Promise<VigilanceMeasuresDto> =>
  api
    .get<VigilanceMeasuresDto>(`/api/admin/verifications/${associationId}/vigilance`)
    .then((r) => r.data);

/**
 * Lists all beneficial owners for an association (retained and discarded).
 * `GET /api/admin/verifications/{associationId}/beneficial-owners`
 */
export const listBeneficialOwners = (associationId: string): Promise<BeneficialOwnerDto[]> =>
  api
    .get<BeneficialOwnerDto[]>(`/api/admin/verifications/${associationId}/beneficial-owners`)
    .then((r) => r.data);

/**
 * Adds a beneficial owner confirmed by the curator.
 * `POST /api/admin/verifications/{associationId}/beneficial-owners`
 */
export const addBeneficialOwner = (
  associationId: string,
  request: AddBeneficialOwnerRequest,
): Promise<BeneficialOwnerDto> =>
  api
    .post<BeneficialOwnerDto>(`/api/admin/verifications/${associationId}/beneficial-owners`, request)
    .then((r) => r.data);

/**
 * Marks a beneficial owner as discarded.
 * `POST /api/admin/verifications/{associationId}/beneficial-owners/{ownerId}/discard` → 204
 */
export const discardBeneficialOwner = (associationId: string, ownerId: string): Promise<void> =>
  api
    .post(`/api/admin/verifications/${associationId}/beneficial-owners/${ownerId}/discard`)
    .then(() => undefined);

/**
 * Returns the four-state indicator of the last onboarding freeze screening for an association.
 * `GET /api/admin/verifications/{associationId}/freeze-screen-status`
 * Deliberately exposes no match detail (tipping-off prevention).
 */
export const getFreezeScreenStatus = (associationId: string): Promise<FreezeScreenStatusDto> =>
  api
    .get<FreezeScreenStatusDto>(`/api/admin/verifications/${associationId}/freeze-screen-status`)
    .then((r) => r.data);

/**
 * Downloads a verification document as a Blob.
 * `GET /api/admin/verifications/{associationId}/documents/{docId}/content`
 * Returns the blob and the filename extracted from the Content-Disposition header.
 */
export const downloadVerificationDocument = async (
  associationId: string,
  docId: string,
): Promise<{ blob: Blob; fileName: string }> => {
  const response = await api.get(
    `/api/admin/verifications/${associationId}/documents/${docId}/content`,
    { responseType: 'blob' },
  );
  const disposition: string = response.headers['content-disposition'] ?? '';
  const match = disposition.match(/filename[^;=\n]*=((['"]).*?\2|[^;\n]*)/);
  const fileName = match ? match[1].replace(/['"]/g, '') : `document-${docId}`;
  return { blob: response.data as Blob, fileName };
};

/**
 * Fetches the association's payment provider and the impact of changing it (no network call to any provider).
 * `GET /api/admin/associations/{associationId}/payment-provider`
 */
export const getPaymentProviderPreview = (associationId: string): Promise<PaymentProviderPreview> =>
  api
    .get<PaymentProviderPreview>(`/api/admin/associations/${associationId}/payment-provider`)
    .then((r) => r.data);

/**
 * Moves the association's new payments to another provider (journaled, emailed to the association without the reason).
 * `PUT /api/admin/associations/{associationId}/payment-provider` — returns the updated preview; 422 on an invalid reason.
 */
export const changePaymentProvider = (
  associationId: string,
  request: ChangePaymentProviderRequest,
): Promise<PaymentProviderPreview> =>
  api
    .put<PaymentProviderPreview>(`/api/admin/associations/${associationId}/payment-provider`, request)
    .then((r) => r.data);

/**
 * Counts the associations' HelloAsso key checks per outcome over `[from, to)`, every outcome listed (0 included).
 * `GET /api/admin/helloasso/link-attempts/stats?from&to` (CURATOR / ADMIN).
 *
 * @param period ISO-8601 bounds of the period.
 */
export const getHelloAssoLinkAttemptStats = (
  period: Pick<HelloAssoLinkAttemptQuery, 'from' | 'to'>,
): Promise<HelloAssoLinkAttemptStats> =>
  api
    .get<HelloAssoLinkAttemptStats>('/api/admin/helloasso/link-attempts/stats', {
      params: { from: period.from, to: period.to },
    })
    .then((r) => r.data);

/**
 * Lists the HelloAsso key checks of `[from, to)`, optionally of one outcome, sorted server-side on the whole period
 * before paging (newest first when no sort is given).
 * `GET /api/admin/helloasso/link-attempts?from&to&outcome&sort&direction&page&size` (CURATOR / ADMIN; size at most 100).
 *
 * @param query period, optional outcome filter, optional sort + direction, and page (defaults: page 0, size 20).
 */
export const listHelloAssoLinkAttempts = ({
  from,
  to,
  outcome,
  sort,
  direction,
  page = 0,
  size = 20,
}: HelloAssoLinkAttemptQuery): Promise<HelloAssoLinkAttemptPage> =>
  api
    .get<HelloAssoLinkAttemptPage>('/api/admin/helloasso/link-attempts', {
      params: {
        from,
        to,
        page,
        size,
        ...(outcome ? { outcome } : {}),
        ...(sort ? { sort, ...(direction ? { direction } : {}) } : {}),
      },
    })
    .then((r) => r.data);
