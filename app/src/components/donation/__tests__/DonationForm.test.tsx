import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, render, screen, fireEvent, waitFor } from '@testing-library/react';
import { DonationForm } from '../DonationForm';
import { PaymentProviderId } from '@/types/paymentProvider';

vi.mock('next-intl', () => ({
  // The key itself; the remaining-funds clause also shows the association name it is given.
  useTranslations: () => (key: string, values?: Record<string, unknown>) =>
    key === 'remainingFunds' ? `${key} ${String(values?.associationName)}` : key,
}));

vi.mock('@/lib/api/public', () => ({
  createGuestDonation: vi.fn(),
  getLegalDocument: vi.fn(),
}));

import { createGuestDonation, getLegalDocument } from '@/lib/api/public';

const mockCreateGuestDonation = createGuestDonation as ReturnType<typeof vi.fn>;
const mockGetLegalDocument = getLegalDocument as ReturnType<typeof vi.fn>;

const CGU_DOC = {
  documentType: 'CGU',
  version: '2026-09-09-0123456789ab',
  format: 'TEXT',
  content: 'Texte des CGU.',
  publishedAt: '2026-09-09T00:00:00Z',
};
const PRIVACY_DOC = {
  documentType: 'PRIVACY',
  version: '2026-11-24-3b459616ea44',
  format: 'TEXT',
  content: 'Texte de la politique de confidentialité.',
  publishedAt: '2026-11-24T00:00:00Z',
};
/** Serves each legal text by type, as `GET /api/public/legal/{type}` does. */
const legalDoc = async (type: string) => (type === 'PRIVACY' ? PRIVACY_DOC : CGU_DOC);
// The form loads the CGU and privacy policy texts on mount and sends their versions as the accepted ones.
mockGetLegalDocument.mockImplementation(legalDoc);

const TRACKING_FIXTURE = {
  campaignId: 'campaign-1',
  campaignName: 'Test Campaign',
  associationName: 'Test Association',
  currency: 'EUR',
};

/**
 * Fills every field the backend still requires.
 *
 * @param birthDate ISO date, or `null` to leave the facultative birth date empty — the case the
 *   widget must accept since the value is only used for the freeze screening and never kept.
 *
 * Async: first lets the CGU text loaded on mount settle, so its version is in the form.
 */
async function fillValidForm(birthDate: string | null = '1990-01-15') {
  await act(async () => {});
  fireEvent.click(screen.getByText('25 €'));
  fireEvent.change(screen.getByLabelText(/identity.email/i), {
    target: { value: 'jean@example.com' },
  });
  fireEvent.change(screen.getByLabelText(/identity.fullName/i), {
    target: { value: 'Jean Dupont' },
  });
  if (birthDate !== null) {
    fireEvent.change(screen.getByLabelText(/identity.birthDate/i), {
      target: { value: birthDate },
    });
  }
  fireEvent.change(screen.getByLabelText(/identity.addressLine1/i), {
    target: { value: '12 rue de la Paix' },
  });
  fireEvent.change(screen.getByLabelText(/identity.postalCode/i), {
    target: { value: '75001' },
  });
  fireEvent.change(screen.getByLabelText(/identity.city/i), {
    target: { value: 'Paris' },
  });
  fireEvent.click(screen.getByLabelText(/consent.label/i));
  fireEvent.click(screen.getByLabelText(/cgu.label/i));
}

describe('DonationForm — skin default', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
  });

  it('renders amount buttons with btn-outline class for unselected amounts', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    const btn10 = screen.getByText('10 €');
    expect(btn10.className).toContain('btn-outline');
    expect(btn10.className).not.toContain('btn-primary');
  });

  it('renders selected amount button with btn-primary class', async () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    fireEvent.click(screen.getByText('25 €'));
    await waitFor(() => {
      expect(screen.getByText('25 €').className).toContain('btn-primary');
      expect(screen.getByText('25 €').className).not.toContain('btn-outline');
    });
  });

  it('uses form-group, form-label, form-input classes for fields', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    const emailInput = screen.getByLabelText(/identity.email/i);
    expect(emailInput.className).toContain('form-input');
    expect(emailInput.closest('.form-group')).not.toBeNull();
  });

  it('submit button uses btn-primary class', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    const btn = screen.getByRole('button', { name: 'submit' });
    expect(btn.className).toContain('btn-primary');
  });
});

describe('DonationForm — skin landing', () => {
  it('renders amount buttons with lp-amount-btn class', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" />,
    );
    expect(screen.getByText('10 €').className).toContain('lp-amount-btn');
  });

  it('selected amount uses lp-amount-btn--active class', async () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" />,
    );
    fireEvent.click(screen.getByText('50 €'));
    await waitFor(() => {
      expect(screen.getByText('50 €').className).toContain('lp-amount-btn--active');
    });
  });

  it('submit button uses lp-submit-btn class', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" />,
    );
    const btn = screen.getByRole('button', { name: 'submit' });
    expect(btn.className).toContain('lp-submit-btn');
  });
});

describe('DonationForm — 409 blocked state', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
  });

  it('shows errors.collectUnavailable and disables form on a 409 COLLECTION_UNAVAILABLE', async () => {
    mockCreateGuestDonation.mockRejectedValue({ response: { status: 409, data: { code: 'COLLECTION_UNAVAILABLE' } } });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(screen.getByText('errors.collectUnavailable')).toBeInTheDocument();
    });
    expect(screen.queryByText('errors.notCollecting')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
  });

  it('collectUnavailable renders the message and an inert form, never the cap-full message', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" collectUnavailable remainingCapacity={0} />,
    );

    expect(screen.getByText('errors.collectUnavailable')).toBeInTheDocument();
    expect(screen.queryByText('errors.capFull')).not.toBeInTheDocument();
    expect(screen.getByText('25 €')).toBeDisabled();
    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
  });

  it('shows errors.notCollecting and disables form on 409 response', async () => {
    mockCreateGuestDonation.mockRejectedValue({ response: { status: 409 } });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(screen.getByText('errors.notCollecting')).toBeInTheDocument();
    });

    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
    expect(screen.getByText('25 €')).toBeDisabled();
  });

  it('shows errors.duplicateSubmit on 429 response, without disabling the form', async () => {
    mockCreateGuestDonation.mockRejectedValue({ response: { status: 429 } });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(screen.getByText('errors.duplicateSubmit')).toBeInTheDocument();
    });

    // Transient — unlike the 409 "not collecting" case, the donor can retry once the window
    // passes, so the form must stay live.
    expect(screen.getByRole('button', { name: 'submit' })).toBeEnabled();
  });

  it('shows errors.submitFailed on generic error', async () => {
    mockCreateGuestDonation.mockRejectedValue(new Error('network'));
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(screen.getByText('errors.submitFailed')).toBeInTheDocument();
    });

    expect(screen.getByRole('button', { name: 'submit' })).not.toBeDisabled();
  });
});

describe('DonationForm — submitLabel prop', () => {
  it('uses custom submitLabel when amount is selected', async () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="default"
        submitLabel={(amount) => (amount ? `Donate ${amount}€` : undefined)}
      />,
    );
    fireEvent.click(screen.getByText('50 €'));
    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Donate 50€' })).toBeInTheDocument();
    });
  });

  it('falls back to submit key when submitLabel returns undefined', () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="default"
        submitLabel={() => undefined}
      />,
    );
    expect(screen.getByRole('button', { name: 'submit' })).toBeInTheDocument();
  });
});

/**
 * Collection cap: a donation above what the campaign may still take must be refused *before* the
 * payment, never refunded after. The backend is the authority (`COLLECTION_CAP_EXCEEDED`); the form
 * only spares the donor a wasted round trip.
 */
describe('DonationForm — collection cap', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
  });

  it('leaves the cap entirely to the backend when no capacity is provided', () => {
    render(<DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />);

    expect(screen.queryByText('amounts.nearingCap')).not.toBeInTheDocument();
    expect(screen.getByText('100 €')).not.toBeDisabled();
  });

  it('disables the presets above the remaining capacity and explains why without disclosing the amount', () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="default"
        remainingCapacity={30}
      />,
    );

    expect(screen.getByText('25 €')).not.toBeDisabled();
    expect(screen.getByText('50 €')).toBeDisabled();
    expect(screen.getByText('100 €')).toBeDisabled();
    expect(screen.getByText('amounts.nearingCap')).toBeInTheDocument();
  });

  it('blocks the submit and explains why when the amount exceeds the capacity', async () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="default"
        remainingCapacity={30}
      />,
    );

    fireEvent.change(screen.getByLabelText(/amounts.custom/i), { target: { value: '80' } });

    await waitFor(() => {
      expect(screen.getByText('errors.capExceeded')).toBeInTheDocument();
    });
    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
  });

  it('renders a full campaign inert', () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="default"
        remainingCapacity={0}
      />,
    );

    expect(screen.getByText('errors.capFull')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
    expect(screen.getByText('10 €')).toBeDisabled();
  });

  /**
   * Landing preview of an unpublished campaign: the goal may still be zero, so the capacity is zero
   * too. Saying "this campaign has reached its cap" there would recreate the confusion the `disabled`
   * state was introduced to prevent.
   */
  it('says nothing about capacity in preview mode', () => {
    render(
      <DonationForm
        widgetToken="clk_test"
        sourceSite={null}
        locale="fr"
            tracking={TRACKING_FIXTURE}
        skin="landing"
        disabled
        remainingCapacity={0}
      />,
    );

    expect(screen.queryByText('errors.capFull')).not.toBeInTheDocument();
    expect(screen.queryByText('amounts.nearingCap')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'submit' })).toBeDisabled();
  });

  /**
   * A cap refusal is not "this association cannot collect": the donor can succeed with a lower
   * amount, so the form must stay live instead of going inert like the generic 409 does.
   */
  it('keeps the form live after a COLLECTION_CAP_EXCEEDED refusal', async () => {
    mockCreateGuestDonation.mockRejectedValue({
      response: { status: 409, data: { code: 'COLLECTION_CAP_EXCEEDED', remainingCapacity: 12 } },
    });
    render(<DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />);

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(screen.getByText('errors.capExceeded')).toBeInTheDocument();
    });
    expect(screen.queryByText('errors.notCollecting')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'submit' })).not.toBeDisabled();
    expect(screen.getByText('25 €')).not.toBeDisabled();
  });
});

describe('DonationForm — disabled prop (landing preview)', () => {
  /** Every control a donor can touch. */
  function controls(): HTMLElement[] {
    return [
      ...screen.getAllByRole('button'),
      ...screen.getAllByRole('textbox'),
      ...screen.getAllByRole('checkbox'),
      screen.getByLabelText(/amounts.custom/i),
    ];
  }

  it('leaves every control enabled by default', () => {
    render(<DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" />);

    expect(controls().every((el) => !(el as HTMLInputElement).disabled)).toBe(true);
  });

  it('disables every control when disabled is set', () => {
    // Preview of an unpublished campaign: the backend refuses the payment (409), so nothing in the
    // form may be clickable — an association clicking a live button would think its page is broken.
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" disabled />,
    );

    // Native form controls use `.disabled`; the CGU/CGV text triggers are `<span role="button">`
    // (no native `.disabled`), so they signal it via `aria-disabled` instead.
    expect(
      controls().every((el) => (el as HTMLInputElement).disabled || el.getAttribute('aria-disabled') === 'true'),
    ).toBe(true);
  });

  it('keeps the skin classes while disabled', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" disabled />,
    );

    const btn = screen.getByRole('button', { name: 'submit' });
    expect(btn.className).toContain('lp-submit-btn');
    expect(btn).toBeDisabled();
  });
});

describe('DonationForm — date de naissance facultative', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
    // The submission is rejected on purpose: the payload is asserted before the redirect, which
    // jsdom cannot perform.
    mockCreateGuestDonation.mockRejectedValue(new Error('network'));
  });

  it('submits with no birth date at all', async () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm(null);
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(mockCreateGuestDonation).toHaveBeenCalled();
    });
    expect(mockCreateGuestDonation.mock.calls[0][1].donorBirthDate).toBeUndefined();
  });

  it('sends the birth date when the donor fills it in', async () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm('1990-01-15');
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => {
      expect(mockCreateGuestDonation).toHaveBeenCalled();
    });
    expect(mockCreateGuestDonation.mock.calls[0][1].donorBirthDate).toBe('1990-01-15');
  });

  it('never asks for a birth city', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    expect(screen.queryByLabelText(/identity.birthCity/i)).toBeNull();
  });

  it('opens the CGU text in a modal instead of navigating away', async () => {
    mockGetLegalDocument.mockResolvedValue({
      documentType: 'CGU',
      version: '2026-08-26',
      content: 'Texte des CGU.',
      publishedAt: '2026-08-26T00:00:00Z',
    });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    fireEvent.click(screen.getByText('cgu.link'));

    expect(mockGetLegalDocument).toHaveBeenCalledWith('CGU');
    await waitFor(() => {
      expect(screen.getByText('Texte des CGU.')).toBeInTheDocument();
    });
  });

  it('opening the CGU/CGV text does not toggle the acceptance checkbox', async () => {
    mockGetLegalDocument.mockResolvedValue({
      documentType: 'CGU',
      version: '2026-08-26',
      content: 'Texte des CGU.',
      publishedAt: '2026-08-26T00:00:00Z',
    });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    const cguCheckbox = screen.getByLabelText(/cgu.label/i) as HTMLInputElement;
    fireEvent.click(cguCheckbox);
    expect(cguCheckbox.checked).toBe(true);

    fireEvent.click(screen.getByText('cgu.link'));
    await waitFor(() => screen.getByText('Texte des CGU.'));

    expect(cguCheckbox.checked).toBe(true);
  });

  it('offers the CGU only — donors are not asked to accept the CGV', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    expect(screen.getByLabelText(/cgu.label/i)).toBeInTheDocument();
    expect(screen.queryByText('cgv.link')).not.toBeInTheDocument();
  });

  it('shows the very CGU version it will send, without toggling the checkbox', async () => {
    mockGetLegalDocument.mockImplementation(legalDoc);
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    await act(async () => {});

    const cguCheckbox = screen.getByLabelText(/cgu.label/i) as HTMLInputElement;
    fireEvent.click(screen.getByText('cgu.link'));
    await waitFor(() => screen.getByText('Texte des CGU.'));

    // Loaded once per text on mount (CGU, privacy policy), never again when opened.
    expect(mockGetLegalDocument).toHaveBeenCalledTimes(2);
    expect(cguCheckbox.checked).toBe(false);
  });

  it('sends the CGU version it loaded', async () => {
    mockGetLegalDocument.mockImplementation(legalDoc);
    mockCreateGuestDonation.mockResolvedValue({ checkoutUrl: 'https://pay.example/x', paymentId: 'p', publicRef: 'r' });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => expect(mockCreateGuestDonation).toHaveBeenCalled());
    const payload = mockCreateGuestDonation.mock.calls[0][1];
    expect(payload.cguAccepted).toBe(true);
    expect(payload.cguVersion).toBe(CGU_DOC.version);
    expect(payload.consent).toBe(true);
    expect(payload.privacyVersion).toBe(PRIVACY_DOC.version);
    expect(payload).not.toHaveProperty('cgvAccepted');
  });

  it('links the GDPR checkbox to the privacy policy it accepts', async () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );
    await act(async () => {});

    const consent = screen.getByLabelText(/consent.label/i) as HTMLInputElement;
    fireEvent.click(screen.getByText('consent.link'));
    await waitFor(() => screen.getByText('Texte de la politique de confidentialité.'));

    expect(mockGetLegalDocument).toHaveBeenCalledWith('PRIVACY');
    expect(consent.checked).toBe(false);
  });

  it('reloads the CGU and asks again on 409 LEGAL_VERSION_OUTDATED', async () => {
    mockGetLegalDocument.mockImplementation(legalDoc);
    mockCreateGuestDonation.mockRejectedValue({ response: { status: 409, data: { code: 'LEGAL_VERSION_OUTDATED' } } });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => expect(screen.getByText('errors.legalOutdated')).toBeInTheDocument());
    // Both texts reloaded, both boxes to tick again.
    expect(mockGetLegalDocument).toHaveBeenCalledTimes(4);
    expect((screen.getByLabelText(/cgu.label/i) as HTMLInputElement).checked).toBe(false);
    expect((screen.getByLabelText(/consent.label/i) as HTMLInputElement).checked).toBe(false);
    // Not a blocking refusal: the donor can tick the box again and resubmit.
    expect(screen.getByRole('button', { name: 'submit' })).toBeEnabled();
  });

  it('refuses to submit when the CGU text could not be loaded', async () => {
    mockGetLegalDocument.mockRejectedValueOnce(new Error('network'));
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => expect(screen.getByText('errors.legalUnavailable')).toBeInTheDocument());
    expect(mockCreateGuestDonation).not.toHaveBeenCalled();
  });
});

describe('DonationForm — amount choice on begin_checkout', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.dataLayer = [];
    Object.defineProperty(window, 'top', { value: { location: { href: '' } }, writable: true });
  });

  it('sends the first amount, the number of changes and the source of the submitted amount', async () => {
    mockCreateGuestDonation.mockResolvedValue({ publicRef: 'ref-1', checkoutUrl: 'https://pay.example' });
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    fireEvent.click(screen.getByText('10 €'));
    await fillValidForm(); // clicks 25 €
    const custom = screen.getByLabelText('amounts.custom');
    // Focusing the field that displays the clicked preset, then leaving it, is not a new choice.
    fireEvent.focus(custom);
    fireEvent.blur(custom);
    fireEvent.change(custom, { target: { value: '30' } });
    fireEvent.blur(custom);
    fireEvent.click(screen.getByRole('button', { name: 'submit' }));

    await waitFor(() => expect(window.dataLayer).toHaveLength(1));
    expect(window.dataLayer?.[0]).toMatchObject({
      event: 'begin_checkout',
      amount_source: 'custom',
      first_amount: 10,
      amount_changes: 3,
    });
  });
});

describe('DonationForm — HelloAsso association (flow §5bis)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
  });

  const renderHelloAsso = (props: Partial<React.ComponentProps<typeof DonationForm>> = {}) =>
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" paymentProvider={PaymentProviderId.HELLOASSO}
            submitLabel={() => 'Donner 25 €'} {...props} />,
    );

  it('replaces the submit button by HelloAsso\'s official button, labelled, with the cart text and the link', () => {
    renderHelloAsso();

    const pay = screen.getByRole('button', { name: 'helloasso.payAria' });
    expect(pay).toHaveAttribute('type', 'submit');
    expect(pay).toHaveClass('HaPayButton');
    expect(screen.queryByRole('button', { name: 'Donner 25 €' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'submit' })).not.toBeInTheDocument();

    // Cart text right above the button, verbatim from the imposed messages.
    const cart = screen.getByTestId('ha-cart-text');
    expect(cart).toHaveTextContent('cartText');
    expect(cart.compareDocumentPosition(pay) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();

    const link = screen.getByRole('link', { name: 'helloasso.howItWorks' });
    expect(link).toHaveAttribute('href', 'https://www.helloasso.com/comment-ca-marche');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', expect.stringContaining('noopener'));
  });

  it('submits the donation like the regular button', async () => {
    mockCreateGuestDonation.mockRejectedValue({ response: { status: 409 } });
    renderHelloAsso();

    await fillValidForm();
    fireEvent.click(screen.getByRole('button', { name: 'helloasso.payAria' }));

    await waitFor(() => expect(mockCreateGuestDonation).toHaveBeenCalledTimes(1));
  });

  it('keeps the same blocking rules: inert when collection is unavailable', () => {
    renderHelloAsso({ collectUnavailable: true });

    expect(screen.getByRole('button', { name: 'helloasso.payAria' })).toBeDisabled();
  });

  it('shows none of HelloAsso\'s elements for a Mollie association', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" paymentProvider={PaymentProviderId.MOLLIE} />,
    );

    expect(screen.getByRole('button', { name: 'submit' })).toBeInTheDocument();
    expect(screen.queryByTestId('ha-cart-text')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'helloasso.howItWorks' })).not.toBeInTheDocument();
  });
});

describe('DonationForm — remaining-funds clause (bilan subtask 0.2)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Object.defineProperty(window, 'top', { value: window, writable: true });
  });

  it('shows the clause with the association name before the submit button', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="default" />,
    );

    const clause = screen.getByTestId('remaining-funds-clause');
    expect(clause).toHaveTextContent('remainingFunds Test Association');
    const submit = screen.getByRole('button', { name: 'submit' });
    expect(clause.compareDocumentPosition(submit) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('keeps the clause above HelloAsso\'s block, so that the cart text stays right above its button', () => {
    render(
      <DonationForm widgetToken="clk_test" sourceSite={null} locale="fr"
            tracking={TRACKING_FIXTURE} skin="landing" paymentProvider={PaymentProviderId.HELLOASSO} />,
    );

    const clause = screen.getByTestId('remaining-funds-clause');
    expect(clause).toHaveTextContent('remainingFunds Test Association');
    const cart = screen.getByTestId('ha-cart-text');
    expect(clause.compareDocumentPosition(cart) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(cart.closest('.ha-checkout')).not.toContainElement(clause);
  });
});
