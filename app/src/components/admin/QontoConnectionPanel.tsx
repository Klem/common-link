'use client';

import { useCallback, useEffect, useState } from 'react';
import { useSearchParams } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import { authorizeQonto, getQontoConnection, isQontoNotConfigured } from '@/lib/api/qonto';
import { QontoConnectionStatus, QontoWebhookStatus, type QontoConnection } from '@/types/qonto';

/** Result of the OAuth callback, read from the query string the API redirects to (`?qonto=…`). */
const CallbackResult = { CONNECTED: 'connected', ERROR: 'error' } as const;
type CallbackResult = typeof CallbackResult[keyof typeof CallbackResult];

/** Why "Connecter Qonto" could not start (also the i18n key under `connectError`). */
const ConnectError = { NOT_CONFIGURED: 'notConfigured', FAILED: 'failed' } as const;
type ConnectError = typeof ConnectError[keyof typeof ConnectError];

/** Error reasons the public callback may send (`reason=`); anything else is shown as a generic failure. */
const KNOWN_REASONS = ['denied', 'missing-params', 'state-invalid', 'exchange-failed', 'wrong-organization'] as const;

/**
 * Shape of the organization id the callback sends with `reason=wrong-organization` (the API keeps ASCII letters, digits
 * and hyphens, 64 at most); anything else is not shown.
 */
const ORGANIZATION_ID_PATTERN = /^[A-Za-z0-9-]{1,64}$/;

/** Webhook outcomes the public callback may send (`webhook=`). */
const KNOWN_WEBHOOK_OUTCOMES = ['subscribed', 'not-configured', 'failed'] as const;

const STATUS_BADGE: Record<QontoConnectionStatus, string> = {
  [QontoConnectionStatus.NOT_CONNECTED]: 'badge badge-ended',
  [QontoConnectionStatus.ACTIVE]: 'badge badge-active',
  [QontoConnectionStatus.BROKEN]: 'badge badge-urgent',
};

const WEBHOOK_BADGE: Record<QontoWebhookStatus, string> = {
  [QontoWebhookStatus.NOT_CONFIGURED]: 'badge badge-ended',
  [QontoWebhookStatus.ABSENT]: 'badge badge-draft',
  [QontoWebhookStatus.ACTIVE]: 'badge badge-active',
};

/**
 * Curator space, "Qonto" page: state of CommonLink's own Qonto connection (OAuth) and the "Connecter Qonto" button
 * (SEPA mandate sprint, decision n°31). The button asks the API for the authorization URL and sends the browser there;
 * Qonto then comes back through the API's public callback, which redirects here with `?qonto=connected|error`.
 * Access is CURATOR only, on the API side too (`/api/admin/qonto/**`).
 */
export default function QontoConnectionPanel() {
  const t = useTranslations('admin.qonto');
  const locale = useLocale();
  const searchParams = useSearchParams();
  const [connection, setConnection] = useState<QontoConnection | null>(null);
  const [loadError, setLoadError] = useState(false);
  const [connecting, setConnecting] = useState(false);
  const [connectError, setConnectError] = useState<ConnectError | null>(null);

  const load = useCallback(() => {
    setLoadError(false);
    getQontoConnection()
      .then(setConnection)
      .catch(() => setLoadError(true));
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const connect = async () => {
    setConnecting(true);
    setConnectError(null);
    try {
      const { authorizationUrl } = await authorizeQonto();
      window.location.assign(authorizationUrl);
    } catch (error) {
      setConnectError(isQontoNotConfigured(error) ? ConnectError.NOT_CONFIGURED : ConnectError.FAILED);
      setConnecting(false);
    }
  };

  const formatDate = (iso: string | null) =>
    iso ? new Date(iso).toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'short' }) : '—';

  const result = searchParams.get('qonto') as CallbackResult | null;
  const reason = searchParams.get('reason');
  const webhookOutcome = searchParams.get('webhook');
  const reasonKey = KNOWN_REASONS.find((r) => r === reason) ?? 'unknown';
  const webhookKey = KNOWN_WEBHOOK_OUTCOMES.find((w) => w === webhookOutcome);
  const receivedOrganization = searchParams.get('organization');
  const shownReceivedOrganization =
    reasonKey === 'wrong-organization' && receivedOrganization && ORGANIZATION_ID_PATTERN.test(receivedOrganization)
      ? receivedOrganization
      : null;

  return (
    <div className="page">
      <div className="page-head">
        <div>
          <h1>{t('title')}</h1>
          <p>{t('subtitle')}</p>
        </div>
      </div>

      {result === CallbackResult.CONNECTED && (
        <div className="alert alert-success alert-spaced" role="status">
          {t('callback.connected')}
          {webhookKey && <> {t(`callback.webhook.${webhookKey}`)}</>}
        </div>
      )}
      {result === CallbackResult.ERROR && (
        <div className="alert alert-error alert-spaced" role="alert">
          {t(`callback.error.${reasonKey}`)}
          {shownReceivedOrganization && (
            <>
              {' '}{t('callback.receivedOrganization')}{' '}
              <span className="mono" data-testid="qonto-received-organization">{shownReceivedOrganization}</span>
            </>
          )}
        </div>
      )}

      <div className="cm-card">
        <div className="cm-card-title">{t('connection.title')}</div>
        {!connection && !loadError && <p className="form-hint">{t('loading')}</p>}
        {loadError && <p className="form-error" role="alert">{t('loadError')}</p>}
        {connection && (
          <>
            <dl className="qonto-facts">
              <dt>{t('connection.status')}</dt>
              <dd>
                <span className={STATUS_BADGE[connection.status]} data-testid="qonto-status">
                  {t(`status.${connection.status}`)}
                </span>
                {connection.demoMode && <span className="badge badge-draft">{t('demoMode')}</span>}
              </dd>
              {connection.status !== QontoConnectionStatus.NOT_CONNECTED && (
                <>
                  <dt>{t('connection.organization')}</dt>
                  <dd data-testid="qonto-organization">
                    {connection.organizationLegalName && <span>{connection.organizationLegalName}</span>}
                    {connection.organizationId
                      ? <span className="mono">{connection.organizationId}</span>
                      : !connection.organizationLegalName && t('connection.organizationUnknown')}
                  </dd>
                  <dt>{t('connection.connectedAt')}</dt>
                  <dd>{formatDate(connection.connectedAt)}</dd>
                  <dt>{t('connection.connectedBy')}</dt>
                  <dd>{connection.connectedByEmail ?? '—'}</dd>
                  <dt>{t('connection.lastRefreshAt')}</dt>
                  <dd>{formatDate(connection.lastRefreshAt)}</dd>
                </>
              )}
              {connection.status === QontoConnectionStatus.BROKEN && (
                <>
                  <dt>{t('connection.brokenAt')}</dt>
                  <dd>{formatDate(connection.brokenAt)}</dd>
                </>
              )}
              <dt>{t('webhook.label')}</dt>
              <dd>
                <span className={WEBHOOK_BADGE[connection.webhook]} data-testid="qonto-webhook">
                  {t(`webhook.${connection.webhook}`)}
                </span>
                {connection.webhook === QontoWebhookStatus.ACTIVE && (
                  <> {t('webhook.since', { date: formatDate(connection.webhookSubscribedAt) })}</>
                )}
              </dd>
              {connection.grantedScopes.length > 0 && (
                <>
                  <dt>{t('scopes.granted')}</dt>
                  <dd>{connection.grantedScopes.join(', ')}</dd>
                </>
              )}
              {connection.status !== QontoConnectionStatus.NOT_CONNECTED && connection.missingScopes.length > 0 && (
                <>
                  <dt>{t('scopes.missing')}</dt>
                  <dd className="form-error" data-testid="qonto-missing-scopes">{connection.missingScopes.join(', ')}</dd>
                </>
              )}
            </dl>

            {connection.status === QontoConnectionStatus.BROKEN && (
              <p className="form-error" role="alert">{t('brokenHint')}</p>
            )}
            <p className="form-hint">{t('hint')}</p>
            <button type="button" className="btn btn-primary btn-sm" onClick={connect} disabled={connecting}>
              {connection.status === QontoConnectionStatus.NOT_CONNECTED ? t('connect') : t('reconnect')}
            </button>
            {connectError && <p className="form-error" role="alert">{t(`connectError.${connectError}`)}</p>}
          </>
        )}
      </div>
    </div>
  );
}
