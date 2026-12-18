import { describe, it, expect, vi, beforeEach, type Mock } from 'vitest';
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
  revokedByAssociation: false,
  invoicesToPayByTransfer: false,
  nonPaymentSuspendedOn: null,
  dueInvoicesDebitOn: null,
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
let onCancelRequest: Mock<TabProps['onCancelRequest']>;
let onRevoke: Mock<TabProps['onRevoke']>;
let onDownloadPdf: Mock<TabProps['onDownloadPdf']>;

interface TabExtra {
  isLoading?: boolean;
  loadFailed?: boolean;
  openSignerForm?: boolean;
  onSignerFormOpened?: () => void;
}

/** The tab with [state] over the `base` state (a new element for each `rerender`, the hook's new state). */
function tab(state: Partial<DirectDebitMandateStateDto> | null, extra: TabExtra = {}) {
  return (
    <DirectDebitMandateTab
      state={state === null ? null : { ...base, ...state }}
      isLoading={extra.isLoading ?? false}
      loadFailed={extra.loadFailed ?? false}
      associationName="Les Petits Écoliers"
      headOfficeCity="Paris"
      onSign={onSign}
      onResume={onResume}
      onCancelRequest={onCancelRequest}
      onRevoke={onRevoke}
      onDownloadPdf={onDownloadPdf}
      openSignerForm={extra.openSignerForm}
      onSignerFormOpened={extra.onSignerFormOpened}
    />
  );
}

function renderTab(state: Partial<DirectDebitMandateStateDto> | null, extra: TabExtra = {}) {
  return render(tab(state, extra));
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
  onCancelRequest = vi.fn<TabProps['onCancelRequest']>().mockResolvedValue(ok);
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
        onSign={onSign} onResume={onResume} onCancelRequest={onCancelRequest} onRevoke={onRevoke} onDownloadPdf={onDownloadPdf}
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

  it('says the collection stays suspended when the new signature follows a revocation, titled « à signer »', () => {
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, ...signed, revokedOn: '2027-03-05', pendingRequest: pending, collectSuspended: true });

    expect(screen.getByText('signing.suspended')).toBeInTheDocument();
    expect(screen.getByText(/signing\.replacingTitle/)).toBeInTheDocument();
    expect(screen.queryByText(/signing\.title/)).not.toBeInTheDocument();
  });

  it('says nothing of the collection after a revocation by the button (Q4)', () => {
    renderTab({
      state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, ...signed, revokedOn: '2027-03-05', pendingRequest: pending,
      collectSuspended: true, revokedByAssociation: true,
    });

    expect(screen.queryByText('signing.suspended')).not.toBeInTheDocument();
    expect(screen.getByText(/signing\.replacingTitle/)).toBeInTheDocument();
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

describe('DirectDebitMandateTab — « Annuler cette demande » (Q6)', () => {
  it('a first signature: back to the signer card with empty fields', async () => {
    const first = { state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending, lastSignerName: 'Marie Galante', lastSignerRole: 'Trésorière' };
    const { rerender } = renderTab(first);

    fireEvent.click(screen.getByText('signing.cancelRequest'));
    await waitFor(() => expect(onCancelRequest).toHaveBeenCalledTimes(1));
    rerender(tab({ ...first, state: DirectDebitMandateTabState.NONE, pendingRequest: null }));

    expect(screen.getByText('signer.title')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('');
    expect(screen.getByLabelText(/signer\.role\.label/)).toHaveValue('');
    expect(screen.getByLabelText(/signer\.place\.label/)).toHaveValue('Paris');
  });

  it('a new signature after a revocation: back to the revoked mandate, its form open and prefilled', async () => {
    const renewing = { state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, ...signed, revokedOn: '2027-03-05', pendingRequest: pending, collectSuspended: true };
    const { rerender } = renderTab(renewing);

    fireEvent.click(screen.getByText('signing.cancelRequest'));
    await waitFor(() => expect(onCancelRequest).toHaveBeenCalledTimes(1));
    rerender(tab({ ...renewing, state: DirectDebitMandateTabState.REVOKED, pendingRequest: null }));

    expect(screen.getByText('revoked.title')).toBeInTheDocument();
    expect(screen.queryByText('revoked.signNew')).not.toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('Marie Galante');
  });

  it('a replacement: back to the active mandate with « Changer de compte » open', async () => {
    const replacing = { state: DirectDebitMandateTabState.ACTIVE, ...signed, replacementInProgress: true, pendingRequest: pending };
    const { rerender } = renderTab(replacing);

    fireEvent.click(screen.getByText('signing.cancelRequest'));
    await waitFor(() => expect(onCancelRequest).toHaveBeenCalledTimes(1));
    rerender(tab({ ...replacing, replacementInProgress: false, pendingRequest: null }));

    expect(screen.getByText('signer.changeTitle')).toBeInTheDocument();
    expect(screen.getByLabelText(/signer\.name\.label/)).toHaveValue('Marie Galante');
  });

  it.each([
    [409, 'NO_PENDING_REQUEST', 'errors.stateChanged'],
    [422, 'MANDATE_NOT_CANCELABLE', 'errors.notCancelable'],
    [502, 'QONTO_UNAVAILABLE', 'errors.qontoDown'],
  ])('explains a refusal (%s %s) in the signing card', async (status, code, message) => {
    onCancelRequest.mockResolvedValue(refused(status, code));
    renderTab({ state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, pendingRequest: pending });

    fireEvent.click(screen.getByText('signing.cancelRequest'));

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.getByText('signing.resume')).toBeInTheDocument();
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

describe('DirectDebitMandateTab — suspension for non-payment (B4c)', () => {
  it('shows the banner first, in the J3 alert style, above an active mandate', () => {
    const { container } = renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, nonPaymentSuspendedOn: '2027-02-05' });

    const banner = screen.getByRole('alert');
    expect(banner).toHaveTextContent('nonPaymentSuspended {"date":"05/02/2027"}');
    expect(banner).toHaveClass('pp-row', 'missing');
    expect(container.children[0]).toHaveClass('card', 'no-hover', 'warn');
    expect(container.children[0]).toContainElement(banner);
  });

  it('shows it with no mandate signed too', () => {
    renderTab({ state: DirectDebitMandateTabState.NONE, nonPaymentSuspendedOn: '2027-02-05' });

    expect(screen.getByRole('alert')).toHaveTextContent('nonPaymentSuspended {"date":"05/02/2027"}');
  });

  it('second line: the bank details while an invoice is to pay by transfer, even with an announced debit day', () => {
    renderTab({
      state: DirectDebitMandateTabState.ACTIVE, ...signed, nonPaymentSuspendedOn: '2027-02-05',
      invoicesToPayByTransfer: true, dueInvoicesDebitOn: '2027-03-15',
    });

    const banner = screen.getByRole('alert');
    expect(banner).toHaveTextContent('nonPaymentSuspendedTransfer');
    expect(banner).not.toHaveTextContent('nonPaymentSuspendedDebit');
  });

  it('second line: the announced debit day of the invoices taken up on a new mandate', () => {
    renderTab({
      state: DirectDebitMandateTabState.ACTIVE, ...signed, nonPaymentSuspendedOn: '2027-02-05', dueInvoicesDebitOn: '2027-03-15',
    });

    const banner = screen.getByRole('alert');
    expect(banner).toHaveTextContent('nonPaymentSuspendedDebit {"date":"15/03/2027"}');
    expect(banner).not.toHaveTextContent('nonPaymentSuspendedTransfer');
  });

  it('no second line when nothing is to pay by transfer and no debit day is announced', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, nonPaymentSuspendedOn: '2027-02-05' });

    expect(screen.getByRole('alert').querySelectorAll('.pp-row-lbl p')).toHaveLength(1);
    expect(screen.getByRole('alert')).not.toHaveTextContent(/nonPaymentSuspended(Transfer|Debit)/);
  });

  it('shows nothing when not suspended', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    expect(screen.queryByText(/nonPaymentSuspended/)).not.toBeInTheDocument();
  });
});

describe('DirectDebitMandateTab — revoked', () => {
  it('J3: says the collection is suspended, invoices paid by transfer while one is due, and shows the revoked mandate with its PDF', () => {
    renderTab({
      state: DirectDebitMandateTabState.REVOKED, ...signed, lapsesOn: null, revokedOn: '2027-02-03', collectSuspended: true,
      invoicesToPayByTransfer: true,
    });

    expect(screen.getByText('revoked.warning {"date":"03/02/2027"}')).toBeInTheDocument();
    expect(screen.getByText('revoked.invoices')).toBeInTheDocument();
    expect(screen.getByText('revoked.title')).toBeInTheDocument();
    expect(screen.getByText('RUM-4X7K')).toBeInTheDocument();
    fireEvent.click(screen.getByText(/^📥 pdf$/));
    expect(onDownloadPdf).toHaveBeenCalledTimes(1);
  });

  it('J3 without an invoice due: no sentence on invoices', () => {
    renderTab({ state: DirectDebitMandateTabState.REVOKED, ...signed, revokedOn: '2027-02-03', collectSuspended: true });

    expect(screen.getByText('revoked.warning {"date":"03/02/2027"}')).toBeInTheDocument();
    expect(screen.queryByText('revoked.invoices')).not.toBeInTheDocument();
  });

  it('Q4: revoked by the button, neutral information and no alert', () => {
    const { container } = renderTab({
      state: DirectDebitMandateTabState.REVOKED, ...signed, revokedOn: '2027-03-05', collectSuspended: true, revokedByAssociation: true,
    });

    expect(screen.getByText('revoked.byAssociation {"date":"05/03/2027"}')).toBeInTheDocument();
    expect(container.querySelector('.alert-info')).not.toBeNull();
    expect(container.querySelector('.card.warn')).toBeNull();
    expect(screen.queryByText(/revoked\.warning/)).not.toBeInTheDocument();
    expect(screen.getByText('revoked.signNew')).toBeInTheDocument();
  });

  it('one block order: banner, details, PDF row (a card margin below), then the form', () => {
    const { container } = renderTab({ state: DirectDebitMandateTabState.REVOKED, ...signed, revokedOn: '2027-02-03', collectSuspended: true });

    fireEvent.click(screen.getByText('revoked.signNew'));

    const blocks = Array.from(container.children).map((el) => el.className);
    expect(blocks).toEqual(['card no-hover warn', 'card no-hover', 'sdd-actions block', 'card no-hover']);
    expect(screen.getByText('signer.title')).toBeInTheDocument();
  });

  it('opens the signer form from the Billing screen (`?sign=1`) once the state is read', () => {
    const opened = vi.fn();
    renderTab(
      { state: DirectDebitMandateTabState.REVOKED, ...signed, revokedOn: '2027-02-03', collectSuspended: true },
      { openSignerForm: true, onSignerFormOpened: opened },
    );

    expect(screen.getByText('signer.title')).toBeInTheDocument();
    expect(screen.queryByText('revoked.signNew')).not.toBeInTheDocument();
    expect(opened).toHaveBeenCalledTimes(1);
  });

  it('ignores `?sign=1` in any other state', () => {
    const opened = vi.fn();
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed }, { openSignerForm: true, onSignerFormOpened: opened });

    expect(screen.queryByText('signer.changeTitle')).not.toBeInTheDocument();
    expect(opened).toHaveBeenCalledTimes(1);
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
    expect(screen.getByText('revokeModal.text')).toBeInTheDocument();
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

  it('replaces the button by the grey line of the revocation window when the API would refuse the revocation', () => {
    renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed, revocable: false, revocationBlockedBy: 'CAMPAIGN' });

    expect(screen.queryByText('revoke')).not.toBeInTheDocument();
    expect(screen.getByText('revokeHint')).toBeInTheDocument();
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

describe('DirectDebitMandateTab — after a signature', () => {
  it('shows no banner above the active mandate: a persistent banner is kept for problems only', () => {
    const { container } = renderTab({ state: DirectDebitMandateTabState.ACTIVE, ...signed });

    expect(container.querySelector('.alert-success')).toBeNull();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
