import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import ComplianceDashboardPage from '../page';
import type { Page } from '@/types/payment';
import type { AuditLogEntryDto } from '@/types/compliance';

vi.mock('next-intl', () => ({
  useTranslations: () => (key: string, values?: Record<string, unknown>) =>
    values ? `${key} ${Object.values(values).join(' ')}` : key,
  useLocale: () => 'fr',
}));

vi.mock('next/link', () => ({
  default: ({ href, children }: { href: string; children: React.ReactNode }) => <a href={href}>{children}</a>,
}));

const mockListAuditLog = vi.fn();
vi.mock('@/lib/api/compliance', () => ({
  countOpenAlerts: () => Promise.resolve(0),
  listRegistryScans: () => Promise.resolve({ content: [], totalPages: 0 }),
  listAuditLog: (...args: unknown[]) => mockListAuditLog(...args),
}));

function entry(sequenceNo: number, payload: Record<string, unknown> = {}): AuditLogEntryDto {
  return {
    sequenceNo,
    eventType: 'SANCTION_SYNC_FAILURE',
    subjectId: null,
    actorUserId: null,
    payload,
    occurredAt: '2026-12-17T09:59:20Z',
  };
}

function page(number: number, entries: AuditLogEntryDto[], totalPages = 3): Page<AuditLogEntryDto> {
  return {
    content: entries,
    totalElements: totalPages * 20,
    totalPages,
    number,
    size: 20,
    first: number === 0,
    last: number === totalPages - 1,
  };
}

const row = async (sequenceNo: number) => (await screen.findByText(String(sequenceNo))).closest('tr')!;
const next = () => screen.getByRole('button', { name: 'auditLog.pagination.next' });
const previous = () => screen.getByRole('button', { name: 'auditLog.pagination.previous' });

describe('ComplianceDashboardPage — audit journal', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('opens the raw payload of the clicked entry, whatever its shape, and closes it', async () => {
    const payload = { reason: 'ConnectException: Connection timed out', nested: { list: [1, null] } };
    mockListAuditLog.mockResolvedValue(page(0, [entry(112, payload), entry(111)]));
    render(<ComplianceDashboardPage />);

    fireEvent.click(await row(112));

    const dialog = screen.getByRole('dialog', { name: 'title 112 SANCTION_SYNC_FAILURE' });
    expect(dialog.querySelector('pre')!.textContent).toBe(JSON.stringify(payload, null, 2));

    fireEvent.click(within(dialog).getByRole('button', { name: 'close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('opens with the keyboard, closes with Escape and gives the focus back to the row', async () => {
    mockListAuditLog.mockResolvedValue(page(0, [entry(112)]));
    render(<ComplianceDashboardPage />);
    const line = await row(112);
    line.focus();

    fireEvent.keyDown(line, { key: 'Enter' });
    expect(screen.getByRole('button', { name: 'close' })).toHaveFocus();

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(line).toHaveFocus();
  });

  it('asks the API for each page and disables the pager at both ends', async () => {
    mockListAuditLog.mockImplementation((n: number) => Promise.resolve(page(n, [entry(100 - n)], 2)));
    render(<ComplianceDashboardPage />);
    await row(100);
    expect(previous()).toBeDisabled();

    fireEvent.click(next());
    await row(99);
    expect(mockListAuditLog).toHaveBeenLastCalledWith(1);
    expect(next()).toBeDisabled();
    expect(screen.getByText('auditLog.pagination.pageOf 2 2')).toBeInTheDocument();

    fireEvent.click(previous());
    await row(100);
    expect(mockListAuditLog).toHaveBeenLastCalledWith(0);
  });

  it('keeps the displayed page when the next one fails, and the same button retries it', async () => {
    mockListAuditLog.mockResolvedValueOnce(page(0, [entry(100)]));
    mockListAuditLog.mockRejectedValueOnce(new Error('500'));
    mockListAuditLog.mockResolvedValueOnce(page(1, [entry(80)]));
    render(<ComplianceDashboardPage />);
    await row(100);

    fireEvent.click(next());
    expect(await screen.findByText('auditLog.error')).toBeInTheDocument();
    expect(screen.getByText('100')).toBeInTheDocument();

    fireEvent.click(next());
    await row(80);
    expect(screen.queryByText('auditLog.error')).not.toBeInTheDocument();
  });

  it('ignores a late answer to an earlier request', async () => {
    const resolvers: Array<(p: Page<AuditLogEntryDto>) => void> = [];
    mockListAuditLog.mockResolvedValueOnce(page(1, [entry(80)]));
    render(<ComplianceDashboardPage />);
    await row(80);
    mockListAuditLog.mockImplementation(() => new Promise((resolve) => resolvers.push(resolve)));

    fireEvent.click(next());
    fireEvent.click(previous());
    await act(async () => resolvers[1](page(0, [entry(100)])));
    await act(async () => resolvers[0](page(2, [entry(60)])));

    expect(screen.getByText('100')).toBeInTheDocument();
    expect(screen.queryByText('60')).not.toBeInTheDocument();
  });

  it('shows no pager for a single page, and the empty and error states', async () => {
    mockListAuditLog.mockResolvedValueOnce(page(0, [entry(1)], 1));
    const { unmount } = render(<ComplianceDashboardPage />);
    await row(1);
    expect(screen.queryByRole('button', { name: 'auditLog.pagination.next' })).not.toBeInTheDocument();
    unmount();

    mockListAuditLog.mockResolvedValueOnce(page(0, [], 0));
    const empty = render(<ComplianceDashboardPage />);
    expect(await screen.findByText('auditLog.empty')).toBeInTheDocument();
    empty.unmount();

    mockListAuditLog.mockRejectedValueOnce(new Error('500'));
    render(<ComplianceDashboardPage />);
    await waitFor(() => expect(screen.getByText('auditLog.error')).toBeInTheDocument());
    expect(screen.queryByText('auditLog.loading')).not.toBeInTheDocument();
  });
});
