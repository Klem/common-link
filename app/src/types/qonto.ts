/** State of CommonLink's Qonto connection (`QontoConnectionStatus` in the API). */
export const QontoConnectionStatus = {
  NOT_CONNECTED: 'NOT_CONNECTED',
  ACTIVE: 'ACTIVE',
  BROKEN: 'BROKEN',
} as const;
export type QontoConnectionStatus = typeof QontoConnectionStatus[keyof typeof QontoConnectionStatus];

/** State of the Qonto webhook subscription (`QontoWebhookStatus` in the API). */
export const QontoWebhookStatus = {
  NOT_CONFIGURED: 'NOT_CONFIGURED',
  ABSENT: 'ABSENT',
  ACTIVE: 'ACTIVE',
} as const;
export type QontoWebhookStatus = typeof QontoWebhookStatus[keyof typeof QontoWebhookStatus];

/** `code` of the Problem Details the Qonto curator endpoints answer (`QontoErrorCode` in the API). */
export const QontoErrorCode = {
  QONTO_NOT_CONFIGURED: 'QONTO_NOT_CONFIGURED',
} as const;
export type QontoErrorCode = typeof QontoErrorCode[keyof typeof QontoErrorCode];

/** `GET /api/admin/qonto/connection` (curator space). Instants are ISO strings. */
export interface QontoConnection {
  status: QontoConnectionStatus;
  connectedAt: string | null;
  connectedByEmail: string | null;
  lastRefreshAt: string | null;
  brokenAt: string | null;
  grantedScopes: string[];
  missingScopes: string[];
  webhook: QontoWebhookStatus;
  webhookSubscribedAt: string | null;
  demoMode: boolean;
  /** Qonto id of the connected organization, so that a curator can check it is CommonLink's; null when unknown. */
  organizationId: string | null;
  /** Registered name of the connected organization; null when unknown. */
  organizationLegalName: string | null;
}

/** `POST /api/admin/qonto/connection/authorize`. */
export interface QontoAuthorization {
  authorizationUrl: string;
}
