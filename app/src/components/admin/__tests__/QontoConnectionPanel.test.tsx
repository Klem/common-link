import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import QontoConnectionPanel from '../QontoConnectionPanel';
import { authorizeQonto, getQontoConnection, isQontoNotConfigured } from '@/lib/api/qonto';
import { QontoConnectionStatus, QontoWebhookStatus, type QontoConnection } from '@/types/qonto';

let searchParams = new URLSearchParams();

vi.mock('next-intl', () => ({ useTranslations: () => (key: string) => key, useLocale: () => 'fr' }));
vi.mock('next/navigation', () => ({ useSearchParams: () => searchParams }));
vi.mock('@/lib/api/qonto', () => ({
  getQontoConnection: vi.fn(),
  authorizeQonto: vi.fn(),
  isQontoNotConfigured: vi.fn(),
}));

const mockedGet = vi.mocked(getQontoConnection);
const mockedAuthorize = vi.mocked(authorizeQonto);
const mockedNotConfigured = vi.mocked(isQontoNotConfigured);

const connection = (overrides: Partial<QontoConnection> = {}): QontoConnection => ({
  status: QontoConnectionStatus.NOT_CONNECTED,
  connectedAt: null,
  connectedByEmail: null,
  lastRefreshAt: null,
  brokenAt: null,
  grantedScopes: [],
  missingScopes: ['webhook', 'offline_access'],
  webhook: QontoWebhookStatus.ABSENT,
  webhookSubscribedAt: null,
  demoMode: false,
  ...overrides,
});

describe('QontoConnectionPanel', () => {
  const assign = vi.fn();
  const originalLocation = window.location;

  beforeEach(() => {
    vi.clearAllMocks();
    searchParams = new URLSearchParams();
    Object.defineProperty(window, 'location', { configurable: true, value: { ...originalLocation, assign } });
  });

  afterEach(() => {
    Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
  });

  it('not connected: shows the state and the connect button, no missing-scope warning', async () => {
    mockedGet.mockResolvedValue(connection());

    render(<QontoConnectionPanel />);

    expect(await screen.findByTestId('qonto-status')).toHaveTextContent('status.NOT_CONNECTED');
    expect(screen.getByRole('button', { name: 'connect' })).toBeInTheDocument();
    expect(screen.queryByTestId('qonto-missing-scopes')).not.toBeInTheDocument();
  });

  it('active: shows who connected, the granted and missing scopes, the webhook state, and offers to reconnect', async () => {
    mockedGet.mockResolvedValue(connection({
      status: QontoConnectionStatus.ACTIVE,
      connectedAt: '2026-12-03T10:00:00Z',
      connectedByEmail: 'curator@common-link.org',
      lastRefreshAt: '2026-12-03T10:00:00Z',
      grantedScopes: ['webhook'],
      missingScopes: ['offline_access'],
      webhook: QontoWebhookStatus.ACTIVE,
      webhookSubscribedAt: '2026-12-03T10:00:00Z',
    }));

    render(<QontoConnectionPanel />);

    expect(await screen.findByTestId('qonto-status')).toHaveTextContent('status.ACTIVE');
    expect(screen.getByText('curator@common-link.org')).toBeInTheDocument();
    expect(screen.getByTestId('qonto-missing-scopes')).toHaveTextContent('offline_access');
    expect(screen.getByTestId('qonto-webhook')).toHaveTextContent('webhook.ACTIVE');
    expect(screen.getByRole('button', { name: 'reconnect' })).toBeInTheDocument();
  });

  it('broken: warns that Qonto must be connected again', async () => {
    mockedGet.mockResolvedValue(connection({ status: QontoConnectionStatus.BROKEN, brokenAt: '2026-12-03T10:00:00Z' }));

    render(<QontoConnectionPanel />);

    expect(await screen.findByText('brokenHint')).toBeInTheDocument();
  });

  it('connect: sends the browser to the authorization URL returned by the API', async () => {
    mockedGet.mockResolvedValue(connection());
    mockedAuthorize.mockResolvedValue({ authorizationUrl: 'https://oauth.example/auth?state=s' });

    render(<QontoConnectionPanel />);
    fireEvent.click(await screen.findByRole('button', { name: 'connect' }));

    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://oauth.example/auth?state=s'));
  });

  it('connect refused because the server is not configured: says so, no navigation', async () => {
    mockedGet.mockResolvedValue(connection());
    mockedAuthorize.mockRejectedValue(new Error('503'));
    mockedNotConfigured.mockReturnValue(true);

    render(<QontoConnectionPanel />);
    fireEvent.click(await screen.findByRole('button', { name: 'connect' }));

    expect(await screen.findByText('connectError.notConfigured')).toBeInTheDocument();
    expect(assign).not.toHaveBeenCalled();
  });

  it('callback result: connected with the webhook outcome', async () => {
    searchParams = new URLSearchParams('qonto=connected&webhook=subscribed');
    mockedGet.mockResolvedValue(connection({ status: QontoConnectionStatus.ACTIVE }));

    render(<QontoConnectionPanel />);

    expect(await screen.findByRole('status')).toHaveTextContent('callback.connected');
    expect(screen.getByRole('status')).toHaveTextContent('callback.webhook.subscribed');
  });

  it('callback result: a known error reason, and an unknown one shown as generic', async () => {
    searchParams = new URLSearchParams('qonto=error&reason=state-invalid');
    mockedGet.mockResolvedValue(connection());
    const { unmount } = render(<QontoConnectionPanel />);
    expect(await screen.findByText('callback.error.state-invalid')).toBeInTheDocument();
    unmount();

    searchParams = new URLSearchParams('qonto=error&reason=<script>');
    render(<QontoConnectionPanel />);
    expect(await screen.findByText('callback.error.unknown')).toBeInTheDocument();
  });

  it('load failure: shows an error', async () => {
    mockedGet.mockRejectedValue(new Error('500'));

    render(<QontoConnectionPanel />);

    expect(await screen.findByText('loadError')).toBeInTheDocument();
  });
});
