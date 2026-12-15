import { describe, it, expect, vi, beforeEach, afterEach, type Mock } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { DirectDebitMandateTab } from '@/components/settings/DirectDebitMandateTab';
import {
  DirectDebitMandateSignatureKind,
  DirectDebitMandateTabState,
  type DirectDebitMandateStateDto,
} from '@/types/directDebitMandate';
import type { DirectDebitMandateActionResult } from '@/hooks/dashboard/useDirectDebitMandate';

// Keys come back as is, followed by their values: the assertions see what the component passes.
vi.mock('next-intl', () => ({
  useTranslations: () => (key: string, values?: Record<string, unknown>) =>
    values ? `${key} ${JSON.stringify(values)}` : key,
  useLocale: () => 'fr',
}));

const base: DirectDebitMandateStateDto = {
  state: DirectDebitMandateTabState.NONE,
  replacementInProgress: false,
  uniqueMandateReference: null,
  maskedIban: null,
  signedOn: null,
  signerName: null,
  signerRole: null,
  signaturePlace: null,
  lapsesOn: null,
  lastDebitOn: null,
  revokedOn: null,
  pdfAvailable: false,
  collectSuspended: false,
  pendingRequest: null,
  lastSignerName: null,
  lastSignerRole: null,
  creditorName: 'CommonLink SAS',
  creditorIdentifier: 'FR77ZZZ8B4614',
  revocable: true,
  revocationBlockedBy: null,
  dueOnSignature: null,
  signedAfterRevocation: false,
};

const signed: Partial<DirectDebitMandateStateDto> = {
  uniqueMandateReference: 'RUM-4X7K',
  maskedIban: 'FR92 •••• •••• •••• •••• 6L29',
  signedOn: '2026-12-04',
  signerName: 'Marie Galante',
  signerRole: 'Trésorière',
  signaturePlace: 'Vallauris',
  lapsesOn: '2029-12-04',
  pdfAvailable: true,
  lastSignerName: 'Marie Galante',
  lastSignerRole: 'Trésorière',
};

const pending = { requestedAt: '2026-12-20T09:05:00Z', signerName: 'Marie Galante', signerRole: 'Trésorière' };

const ok: DirectDebitMandateActionResult = { ok: true };
const refused = (status: number | null, code: string | null): DirectDebitMandateActionResult =>
  ({ ok: false, failure: { status, code } });

type TabProps = React.ComponentProps<typeof DirectDebitMandateTab>;
let onSign: Mock<TabProps['onSign']>;
let onResume: Mock<TabProps['onResume']>;
let onRevoke: Mock<TabProps['onRevoke']>;
let onDownloadPdf: Mock<TabProps['onDownloadPdf']>;

function renderTab(state: Partial<DirectDebitMandateStateDto> | null, extra: { isLoading?: boolean; loadFailed?: boolean } = {}) {
  return render(
    <DirectDebitMandateTab
      state={state === null ? null : { ...base, ...state }}
      isLoading={extra.isLoading ?? false}
      loadFailed={extra.loadFailed ?? false}
      associationName="Les Petits Écoliers"
      headOfficeCity="Paris"
      onSign={onSign}
      onResume={onResume}
      onRevoke={onRevoke}
      onDownloadPdf={onDownloadPdf}
    />,
  );
}

const submitButton = () => screen.getByRole('button', { name: /signer\.(submit|opening)/ });

/** Fills the signer card and ticks the box. */
function fillForm(name = 'Marie Galante', role = 'Trésorière', place = 'Paris') {
  fireEvent.change(screen.getByLabelText(/signer\.name\.label/), { target: { value: name } });
  fireEvent.change(screen.getByLabelText(/signer\.role\.label/), { target: { value: role } });
  fireEvent.change(screen.getByLabelText(/signer\.place\.label/), { target: { value: place } });
  fireEvent.click(screen.getByRole('checkbox'));
}

beforeEach(() => {
  onSign = vi.fn<TabProps['onSign']>().mockResolvedValue(ok);
  onResume = vi.fn<TabProps['onResume']>().mockResolvedValue(ok);
  onRevoke = vi.fn<TabProps['onRevoke']>().mockResolvedValue(ok);
  onDownloadPdf = vi.fn<TabProps['onDownloadPdf']>();
});

describe('DirectDebitMandateTab — loading', () => {
  it('shows the loader, then the read error when the first read failed', () => {
    const { rerender } = renderTab(null, { isLoading: true });
    expect(screen.getByText('loading')).toBeInTheDocument();

    rerender(
      <DirectDebitMandateTab
        state={null} isLoading={false} loadFailed associationName="A" headOfficeCity=""
        onSign={onSign} onResume={onResume} onRevoke={onRevoke} onDownloadPdf={onDownloadPdf}
      />,
    );
    expect(screen.getByText('loadError')).toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — not signed (signer card)', () => {
  it('shows the introduction and the signer card, the place prefilled with the head office city', () => {
    renderTab({});

    expect(screen.getByText(/intro\.title/)).toBeInTheDocument();
    expect(screen.getByText('signer.title')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.place\.label/)).toHaveValue('Paris');
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('');
    expect(screen.getByText(/signer\.authorised.*Les Petits Écoliers/)).toBeInTheDocument();
    expect(screen.queryByText('signer.cancel')).not.toBeInTheDocument();
  });

  it('prefills name and role with the last signer declared', () => {
    renderTab({ lastSignerName: 'Jean Dupont', lastSignerRole: 'Président' });

    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('Jean Dupont');
    expect(screen.getByLabelText(/signer\.role\.label/)).toHaveValue('Président');
  });

  it('keeps the button disabled until every field is filled and the box ticked, as the API rules (rule 8)', () => {
    renderTab({});
    expect(submitButton()).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/signer\.name\.label/), { target: { value: 'Marie' } });
    fireEvent.change(screen.getByLabelText(/signer\.role\.label/), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('checkbox'));
    expect(submitButton()).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/signer\.role\.label/), { target: { value: 'Trésorière' } });
    expect(submitButton()).toBeEnabled();
  });

  it('caps each field at the API maximum length', () => {
    renderTab({});

    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveAttribute('maxLength', '255');
    expect(screen.getByLabelText(/signer\.role\.label/)).toHaveAttribute('maxLength', '100');
    expect(screen.getByLabelText(/signer\.place\.label/)).toHaveAttribute('maxLength', '100');
  });

  it('flags a field left blank once visited', () => {
    renderTab({});
    const name = screen.getByLabelText(/signer\.name\.label/);

    fireEvent.blur(name);

    expect(screen.getByText('signer.name.required')).toBeInTheDocument();
    expect(name).toHaveClass('invalid');
  });

  it('sends a first signature with the trimmed declaration', async () => {
    renderTab({});
    fillForm('  Marie Galante ', ' Trésorière', 'Paris ');

    fireEvent.click(submitButton());

    await waitFor(() => expect(onSign).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.SIGNATURE, {
      signerName: 'Marie Galante', signerRole: 'Trésorière', signaturePlace: 'Paris', authorised: true,
    }));
  });

  it('shows a field refusal of the API under its field', async () => {
    onSign.mockResolvedValue(refused(422, 'SIGNER_ROLE_TOO_LONG'));
    renderTab({});
    fillForm();

    fireEvent.click(submitButton());

    expect(await screen.findByText('signer.tooLong {"max":100}')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.role\.label/)).toHaveClass('invalid');
  });

  it.each([
    [502, 'QONTO_UNAVAILABLE', 'errors.qontoDown'],
    [503, 'QONTO_NOT_CONFIGURED', 'errors.notAvailable'],
    [409, null, 'errors.bankFirst'],
    [409, 'MANDATE_ALREADY_ACTIVE', 'errors.stateChanged'],
    [null, null, 'errors.generic'],
  ])('explains a refusal %s %s in the card', async (status, code, message) => {
    onSign.mockResolvedValue(refused(status, code));
    renderTab({});
    fillForm();

    fireEvent.click(submitButton());

    expect(await screen.findByText(message)).toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — signature in progress', () => {
  it('shows the pending request and reopens Qonto\'s page on "Reprendre la signature"', async () => {
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending });

    expect(screen.getByText(/signing\.title/)).toBeInTheDocument();
    expect(screen.getByText(/signing\.requested.*"name":"Marie Galante","role":"Trésorière"/)).toBeInTheDocument();
    expect(screen.queryByText('signing.suspended')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('signing.resume'));

    await waitFor(() => expect(onResume).toHaveBeenCalledTimes(1));
  });

  it('says the collection stays suspended when the new signature follows a revocation', () => {
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending, collectSuspended: true });

    expect(screen.getByText('signing.suspended')).toBeInTheDocument();
  });

  it('opens the signer card again, box unticked, when the link expired', async () => {
    onResume.mockResolvedValue(refused(409, 'SIGNATURE_LINK_EXPIRED'));
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending, lastSignerName: 'Marie Galante', lastSignerRole: 'Trésorière' });

    fireEvent.click(screen.getByText('signing.resume'));

    expect(await screen.findByText('signer.linkExpired')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('Marie Galante');
    expect(screen.getByRole('checkbox')).not.toBeChecked();
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(submitButton());
    await waitFor(() => expect(onSign).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.SIGNATURE, expect.anything()));
  });

  it('explains a resume refused by Qonto in the card', async () => {
    onResume.mockResolvedValue(refused(502, 'QONTO_UNAVAILABLE'));
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending });

    fireEvent.click(screen.getByText('signing.resume'));

    expect(await screen.findByText('errors.qontoDown')).toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — active', () => {
  it('shows the details as received, the masked account untouched and CommonLink as creditor', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    expect(screen.getByText(/active\.title/)).toBeInTheDocument();
    expect(screen.getByText('RUM-4X7K')).toBeInTheDocument();
    expect(screen.getByText('FR92 •••• •••• •••• •••• 6L29')).toBeInTheDocument();
    expect(screen.getByText('rows.signedValue {"date":"04/12/2026","name":"Marie Galante","role":"Trésorière"}')).toBeInTheDocument();
    expect(screen.getByText('Vallauris')).toBeInTheDocument();
    expect(screen.getByText('rows.creditorValue {"name":"CommonLink SAS","ics":"FR77ZZZ8B4614"}')).toBeInTheDocument();
  });

  it('downloads the PDF', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText(/^📥 pdf$/));

    expect(onDownloadPdf).toHaveBeenCalledTimes(1);
  });

  it('opens "Changer de compte", prefilled, and sends a replacement; "Annuler" closes it', async () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText('change'));
    expect(screen.getByText('signer.changeTitle')).toBeInTheDocument();
    expect(screen.getByText('signer.changeInfo')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('Marie Galante');
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(submitButton());
    await waitFor(() => expect(onSign).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.REPLACEMENT, expect.anything()));

    fireEvent.click(screen.getByText('change'));
    fireEvent.click(screen.getByText('signer.cancel'));
    expect(screen.queryByText('signer.changeTitle')).not.toBeInTheDocument();
    expect(screen.getByText(/active\.title/)).toBeInTheDocument();
  });

  it('shows the pending replacement above the active mandate and hides "Changer de compte"', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, replacementInProgress: true, pendingRequest: pending });

    expect(screen.getByText(/signing\.replacingTitle/)).toBeInTheDocument();
    expect(screen.getByText(/active\.title/)).toBeInTheDocument();
    expect(screen.queryByText('change')).not.toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — lapsed', () => {
  it('warns, keeps the collection running, shows the lapse date and the form of a replacement', async () => {
    renderTab({ state: DirectDebitMandateTabState.LAPSED, ...signed, lapsesOn: '2029-12-04' });

    expect(screen.getByText('lapsed.warning')).toBeInTheDocument();
    expect(screen.getByText('lapsed.text')).toBeInTheDocument();
    expect(screen.getByText('04/12/2029')).toBeInTheDocument();
    expect(screen.queryByText('rows.lastDebit')).not.toBeInTheDocument();
    expect(screen.queryByText('revoke')).not.toBeInTheDocument();
    expect(screen.getByText('signer.title')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(submitButton());
    await waitFor(() => expect(onSign).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.REPLACEMENT, expect.anything()));
  });

  it('shows the last debit when there was one', () => {
    renderTab({ state: DirectDebitMandateTabState.LAPSED, ...signed, lastDebitOn: '2026-12-15' });

    expect(screen.getByText('rows.lastDebit')).toBeInTheDocument();
    expect(screen.getByText('15/12/2026')).toBeInTheDocument();
  });

  it('shows the pending replacement instead of the form', () => {
    renderTab({ state: DirectDebitMandateTabState.LAPSED, ...signed, replacementInProgress: true, pendingRequest: pending });

    expect(screen.getByText(/signing\.replacingTitle/)).toBeInTheDocument();
    expect(screen.queryByText('signer.title')).not.toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — revoked', () => {
  it('says the collection is suspended, invoices paid by transfer, and shows the revoked mandate with its PDF', () => {
    renderTab({ state: DirectDebitMandateTabState.REVOKED, ...signed, lapsesOn: null, revokedOn: '2027-02-03', collectSuspended: true });

    expect(screen.getByText('revoked.warning {"date":"03/02/2027"}')).toBeInTheDocument();
    expect(screen.getByText('revoked.invoices')).toBeInTheDocument();
    expect(screen.getByText('revoked.title')).toBeInTheDocument();
    expect(screen.getByText('RUM-4X7K')).toBeInTheDocument();
    fireEvent.click(screen.getByText(/^📥 pdf$/));
    expect(onDownloadPdf).toHaveBeenCalledTimes(1);
  });

  it('opens the signer card for a new signature, never a replacement', async () => {
    renderTab({ state: DirectDebitMandateTabState.REVOKED, ...signed, revokedOn: '2027-02-03', collectSuspended: true });

    fireEvent.click(screen.getByText('revoked.signNew'));
    expect(screen.queryByText('revoked.signNew')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(submitButton());

    await waitFor(() => expect(onSign).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.SIGNATURE, expect.anything()));
  });
});

describe('DirectDebitMandateTab — revocation window', () => {
  it('asks for a plain confirmation (nothing is due when revocable), then revokes', async () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText('revoke'));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText('revokeModal.title')).toBeInTheDocument();
    expect(screen.queryByText('revokeModal.suspend')).not.toBeInTheDocument();
    expect(screen.queryByText('revoked.invoices')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('revokeModal.confirm'));

    await waitFor(() => expect(onRevoke).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('keeps the window open with Qonto\'s message when a debit is being processed', async () => {
    onRevoke.mockResolvedValue(refused(422, 'MANDATE_NOT_CANCELABLE'));
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText('revoke'));
    fireEvent.click(screen.getByText('revokeModal.confirm'));

    expect(await screen.findByText('errors.notCancelable')).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it.each([
    ['CAMPAIGN', 'REVOCATION_BLOCKED_BY_CAMPAIGN', 'errors.blockedByCampaign'],
    ['INVOICE', 'REVOCATION_BLOCKED_BY_INVOICE', 'errors.blockedByInvoice'],
  ])('says why when the API keeps the mandate in force (%s, a stale tab)', async (_blocker, code, message) => {
    onRevoke.mockResolvedValue(refused(409, code));
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText('revoke'));
    fireEvent.click(screen.getByText('revokeModal.confirm'));

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('hides the button, with no text in its place, when the API would refuse the revocation', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, revocable: false, revocationBlockedBy: 'CAMPAIGN' });

    expect(screen.queryByText('revoke')).not.toBeInTheDocument();
    expect(screen.queryByText(/stop/i)).not.toBeInTheDocument();
    expect(screen.getByText('change')).toBeInTheDocument();
  });

  it('closes on "Annuler" without revoking', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    fireEvent.click(screen.getByText('revoke'));
    fireEvent.click(screen.getByText('revokeModal.cancel'));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(onRevoke).not.toHaveBeenCalled();
  });
});

describe('DirectDebitMandateTab — message after a new signature', () => {
  afterEach(() => { vi.useRealTimers(); });

  it('after a revocation, with invoices due: the collection resumes, their total and their debit date', () => {
    renderTab({
      state: DirectDebitMandateTabState.ACTIVE, ...signed, signedAfterRevocation: true,
      dueOnSignature: { totalAmount: 48.6, collectionDate: '2027-03-15' },
    });

    const message = screen.getByRole('status');
    expect(message.textContent).toContain('signedDue');
    expect(message.textContent).toContain('"date":"15/03/2027"');
    expect(message.textContent).toMatch(/"amount":"48,60\s€"/);
  });

  it('after a revocation, without invoices due: the collection resumes, for seven days after the signature', () => {
    vi.useFakeTimers({ now: new Date(2027, 2, 8, 12), toFake: ['Date'] });
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, signedOn: '2027-03-01', signedAfterRevocation: true });
    expect(screen.getByRole('status').textContent).toContain('signedResumed');
  });

  it('after a revocation, without invoices due: nothing more than seven days after the signature', () => {
    vi.useFakeTimers({ now: new Date(2027, 2, 9, 12), toFake: ['Date'] });
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, signedOn: '2027-03-01', signedAfterRevocation: true });
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('after an account change, with invoices due: only their total and debit date, the collection never stopped', () => {
    renderTab({
      state: DirectDebitMandateTabState.ACTIVE, ...signed,
      dueOnSignature: { totalAmount: 48.6, collectionDate: '2027-03-15' },
    });

    const message = screen.getByRole('status');
    expect(message.textContent).toContain('dueOnNewMandate');
    expect(message.textContent).not.toContain('signedDue');
    expect(message.textContent).toContain('"date":"15/03/2027"');
  });

  it('after an account change, without invoices due: nothing', () => {
    vi.useFakeTimers({ now: new Date(2026, 11, 5, 12), toFake: ['Date'] });
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
