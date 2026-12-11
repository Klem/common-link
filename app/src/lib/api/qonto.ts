import { isAxiosError } from 'axios';
import api from '@/lib/api';
import { QontoErrorCode, type QontoAuthorization, type QontoConnection } from '@/types/qonto';

/**
 * CommonLink's Qonto connection as stored (no call to Qonto). Curator only.
 * `GET /api/admin/qonto/connection`
 */
export const getQontoConnection = (): Promise<QontoConnection> =>
  api.get<QontoConnection>('/api/admin/qonto/connection').then((r) => r.data);

/**
 * Starts "Connecter Qonto": returns the authorization URL the browser opens. Curator only.
 * `POST /api/admin/qonto/connection/authorize`
 */
export const authorizeQonto = (): Promise<QontoAuthorization> =>
  api.post<QontoAuthorization>('/api/admin/qonto/connection/authorize').then((r) => r.data);

/**
 * Whether a rejection of {@link authorizeQonto} is the `503 QONTO_NOT_CONFIGURED` refusal (OAuth application not
 * configured on this server).
 */
export function isQontoNotConfigured(error: unknown): boolean {
  if (!isAxiosError(error)) return false;
  const code = (error.response?.data as { code?: unknown } | undefined)?.code;
  return code === QontoErrorCode.QONTO_NOT_CONFIGURED;
}
