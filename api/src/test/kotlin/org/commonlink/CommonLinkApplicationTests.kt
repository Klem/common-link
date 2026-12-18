package org.commonlink

import com.fasterxml.jackson.databind.ObjectMapper
import com.ninjasquad.springmockk.MockkBean
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.AssociationRegistryCheckRepository
import org.commonlink.repository.BeneficialOwnerRepository
import org.commonlink.repository.DonorProfileRepository
import org.commonlink.repository.FreezeScreeningMatchRepository
import org.commonlink.repository.UserRepository
import org.commonlink.security.AuthRateLimiter
import org.commonlink.security.ClientIpResolver
import org.commonlink.security.JwtService
import org.commonlink.security.RefreshCookieFactory
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.AssociationComplianceStatusService
import org.commonlink.service.CashOutReceiptService
import org.commonlink.service.HelloAssoFundsReleaseService
import org.commonlink.service.AssociationDashboardService
import org.commonlink.service.AssociationLandingService
import org.commonlink.service.AssociationPaymentService
import org.commonlink.service.HelloAssoCredentialsService
import org.commonlink.service.HelloAssoLinkService
import org.commonlink.service.HelloAssoEligibilityService
import org.commonlink.service.HelloAssoNotificationService
import org.commonlink.service.HelloAssoOnboardingReminderService
import org.commonlink.service.KybDocumentService
import org.commonlink.service.PaymentProviderChangeService
import org.commonlink.service.CampaignReportPdfService
import org.commonlink.service.CampaignReportService
import org.commonlink.service.DonorCampaignReportService
import org.commonlink.service.DonorPayoutBreakdownService
import org.commonlink.service.DonorDonationJourneyService
import org.commonlink.service.DonorEngagementService
import org.commonlink.service.DonorImpactService
import org.commonlink.service.DonorReceiptsService
import org.commonlink.service.DonorRecommendationService
import org.commonlink.service.LegalAcceptanceService
import org.commonlink.service.BridgeWebhookService
import org.commonlink.service.BridgeWebhookSignatureVerifier
import org.commonlink.service.MollieWebhookService
import org.commonlink.service.PublicCampaignDirectoryService
import org.commonlink.service.PublicWidgetService
import org.commonlink.service.AssociationRegistryCheckService
import org.commonlink.service.AssociationService
import org.commonlink.service.BeneficialOwnerService
import org.commonlink.service.AuthService
import org.commonlink.service.VerificationService
import org.commonlink.service.PayeeService
import org.commonlink.service.CampaignService
import org.commonlink.service.CampaignStoryService
import org.commonlink.service.DonorAggregateService
import org.commonlink.service.DonorAssociationService
import org.commonlink.service.DonorDashboardService
import org.commonlink.service.DonorService
import org.commonlink.service.MandatePdfService
import org.commonlink.service.MandateService
import org.commonlink.service.SignatoryService
import org.commonlink.service.MollieConnectService
import org.commonlink.service.MollieOnboardingContextService
import org.commonlink.service.MollieConnectTokenManager
import org.commonlink.service.ComplianceAlertService
import org.commonlink.service.ComplianceAssociationService
import org.commonlink.service.ComplianceAuditLogService
import org.commonlink.service.FreezeScreeningOnboardingService
import org.commonlink.service.OnboardingGateService
import org.commonlink.service.OnchainOutboxService
import org.commonlink.service.PayoutProofService
import org.commonlink.service.accounting.AccountingCategoryResolver
import org.commonlink.service.accounting.AccountingExportProfileService
import org.commonlink.service.accounting.AccountingExportService
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.service.PayoutService
import org.commonlink.service.ReportingService
import org.commonlink.service.SireneSearchService
import org.junit.jupiter.api.Test
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource

/**
 * Smoke test — verifies the web layer + security config load correctly.
 * Uses @WebMvcTest to avoid needing Docker/Testcontainers.
 */
@WebMvcTest
@Import(SecurityConfig::class, ClientIpResolver::class, RefreshCookieFactory::class)
@TestPropertySource(properties = [
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
    "app.frontend-url=http://localhost:3000"
])
class CommonLinkApplicationTests {

    @MockkBean lateinit var authService: AuthService
    @MockkBean lateinit var jwtService: JwtService
    @MockkBean lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean lateinit var userRepository: UserRepository
    @MockkBean lateinit var associationService: AssociationService
    @MockkBean lateinit var donorService: DonorService
    @MockkBean lateinit var payeeService: PayeeService
    @MockkBean private lateinit var campaignService: CampaignService
    @MockkBean private lateinit var campaignStoryService: CampaignStoryService
    @MockkBean private lateinit var sireneSearchService: SireneSearchService
    @MockkBean private lateinit var onchainOutboxService: OnchainOutboxService
    @MockkBean private lateinit var dashboardService: AssociationDashboardService
    @MockkBean private lateinit var associationLandingService: AssociationLandingService
    @MockkBean private lateinit var authRateLimiter: AuthRateLimiter
    @MockkBean private lateinit var donorAggregateService: DonorAggregateService
    @MockkBean private lateinit var donorDashboardService: DonorDashboardService
    @MockkBean private lateinit var donorAssociationService: DonorAssociationService
    @MockkBean private lateinit var donorDonationJourneyService: DonorDonationJourneyService
    @MockkBean private lateinit var donorCampaignReportService: DonorCampaignReportService
    @MockkBean private lateinit var campaignReportPdfService: CampaignReportPdfService
    @MockkBean private lateinit var donorPayoutBreakdownService: DonorPayoutBreakdownService
    @MockkBean private lateinit var donorReceiptsService: DonorReceiptsService
    @MockkBean private lateinit var donorImpactService: DonorImpactService
    @MockkBean private lateinit var donorEngagementService: DonorEngagementService
    @MockkBean private lateinit var donorRecommendationService: DonorRecommendationService
    @MockkBean private lateinit var payoutService: PayoutService
    @MockkBean private lateinit var payoutProofService: PayoutProofService
    @MockkBean private lateinit var accountingOperationService: AccountingOperationService
    @MockkBean private lateinit var accountingCategoryResolver: AccountingCategoryResolver
    @MockkBean private lateinit var accountingExportProfileService: AccountingExportProfileService
    @MockkBean private lateinit var accountingExportService: AccountingExportService
    @MockkBean private lateinit var reportingService: ReportingService
    @MockkBean private lateinit var verificationService: VerificationService
    @MockkBean private lateinit var mandateService: MandateService
    @MockkBean private lateinit var signatoryService: SignatoryService
    @MockkBean private lateinit var mandatePdfService: MandatePdfService
    @MockkBean private lateinit var associationRegistryCheckService: AssociationRegistryCheckService
    @MockkBean private lateinit var beneficialOwnerService: BeneficialOwnerService
    @MockkBean private lateinit var publicWidgetService: PublicWidgetService
    @MockkBean private lateinit var publicCampaignDirectoryService: PublicCampaignDirectoryService
    @MockkBean private lateinit var mollieWebhookService: MollieWebhookService
    @MockkBean private lateinit var bridgeWebhookService: BridgeWebhookService
    @MockkBean private lateinit var bridgeWebhookSignatureVerifier: BridgeWebhookSignatureVerifier
    @MockkBean private lateinit var mollieConnectService: MollieConnectService
    @MockkBean private lateinit var mollieOnboardingContextService: MollieOnboardingContextService
    @MockkBean private lateinit var mollieConnectTokenManager: MollieConnectTokenManager
    @MockkBean private lateinit var freezeScreeningOnboardingService: FreezeScreeningOnboardingService
    @MockkBean private lateinit var onboardingGateService: OnboardingGateService
    @MockkBean private lateinit var complianceAlertService: ComplianceAlertService
    @MockkBean private lateinit var complianceAssociationService: ComplianceAssociationService
    @MockkBean private lateinit var complianceAuditLogService: ComplianceAuditLogService
    @MockkBean private lateinit var associationRegistryCheckRepository: AssociationRegistryCheckRepository
    @MockkBean private lateinit var associationProfileRepository: AssociationProfileRepository
    @MockkBean private lateinit var beneficialOwnerRepository: BeneficialOwnerRepository
    @MockkBean private lateinit var donorProfileRepository: DonorProfileRepository
    @MockkBean private lateinit var freezeScreeningMatchRepository: FreezeScreeningMatchRepository
    @MockkBean private lateinit var associationComplianceStatusService: AssociationComplianceStatusService
    @MockkBean private lateinit var campaignReportService: CampaignReportService
    @MockkBean private lateinit var legalAcceptanceService: LegalAcceptanceService
    @MockkBean private lateinit var associationPaymentService: AssociationPaymentService
    @MockkBean private lateinit var paymentProviderChangeService: PaymentProviderChangeService
    @MockkBean private lateinit var helloAssoCredentialsService: HelloAssoCredentialsService
    @MockkBean private lateinit var helloAssoLinkService: HelloAssoLinkService
    @MockkBean private lateinit var helloAssoEligibilityService: HelloAssoEligibilityService
    @MockkBean private lateinit var helloAssoNotificationService: HelloAssoNotificationService
    @MockkBean private lateinit var helloAssoOnboardingReminderService: HelloAssoOnboardingReminderService
    @MockkBean private lateinit var kybDocumentService: KybDocumentService
    @MockkBean private lateinit var cashOutReceiptService: CashOutReceiptService
    @MockkBean private lateinit var campaignFundsService: org.commonlink.service.CampaignFundsService
    @MockkBean private lateinit var helloAssoFundsReleaseService: HelloAssoFundsReleaseService
    @MockkBean private lateinit var helloAssoLinkAttemptStatsService: org.commonlink.service.HelloAssoLinkAttemptStatsService
    @MockkBean private lateinit var qontoConnectionService: org.commonlink.service.QontoConnectionService
    @MockkBean private lateinit var directDebitMandateSignatureService: org.commonlink.service.DirectDebitMandateSignatureService
    @MockkBean private lateinit var directDebitMandateDocumentService: org.commonlink.service.DirectDebitMandateDocumentService
    @MockkBean private lateinit var directDebitMandateService: org.commonlink.service.DirectDebitMandateService
    @MockkBean private lateinit var directDebitMandateStandingService: org.commonlink.service.DirectDebitMandateStandingService
    @MockkBean private lateinit var directDebitMandateRevocationGuard: org.commonlink.service.DirectDebitMandateRevocationGuard
    @MockkBean private lateinit var directDebitMandateWebhookService: org.commonlink.service.DirectDebitMandateWebhookService
    @MockkBean private lateinit var monthlyInvoiceService: org.commonlink.service.MonthlyInvoiceService
    @MockkBean private lateinit var monthlyInvoiceWriter: org.commonlink.service.MonthlyInvoiceWriter
    @MockkBean private lateinit var monthlyInvoiceIssueService: org.commonlink.service.MonthlyInvoiceIssueService
    @MockkBean private lateinit var monthlyInvoiceDeliverer: org.commonlink.service.MonthlyInvoiceDeliverer
    @MockkBean private lateinit var monthlyInvoiceIssueStore: org.commonlink.service.MonthlyInvoiceIssueStore
    @MockkBean private lateinit var billingQontoContext: org.commonlink.service.BillingQontoContext
    @MockkBean private lateinit var billingDebitService: org.commonlink.service.BillingDebitService
    @MockkBean private lateinit var billingDebitStore: org.commonlink.service.BillingDebitStore
    @MockkBean private lateinit var billingDebitFollower: org.commonlink.service.BillingDebitFollower
    @MockkBean private lateinit var billingDebitReminderService: org.commonlink.service.BillingDebitReminderService
    @MockkBean private lateinit var billingNoticeService: org.commonlink.service.BillingNoticeService
    @MockkBean private lateinit var billingNoticeStore: org.commonlink.service.BillingNoticeStore
    @MockkBean private lateinit var billingTransferWatcher: org.commonlink.service.BillingTransferWatcher
    @MockkBean private lateinit var billingContestService: org.commonlink.service.BillingContestService
    @MockkBean private lateinit var billingSuspensionService: org.commonlink.service.BillingSuspensionService
    @MockkBean private lateinit var billingSuspensionNoticeService: org.commonlink.service.BillingSuspensionNoticeService
    @MockkBean private lateinit var billingSuspensionNoticeStore: org.commonlink.service.BillingSuspensionNoticeStore
    @MockkBean private lateinit var associationBillingService: org.commonlink.service.AssociationBillingService
    @MockkBean private lateinit var billingContestStore: org.commonlink.service.BillingContestStore
    @MockkBean private lateinit var billingRevocationService: org.commonlink.service.BillingRevocationService
    @MockkBean private lateinit var billingRevocationStore: org.commonlink.service.BillingRevocationStore
    @MockkBean private lateinit var directDebitMandateNoticeService: org.commonlink.service.DirectDebitMandateNoticeService
    @MockkBean private lateinit var directDebitMandateNoticeStore: org.commonlink.service.DirectDebitMandateNoticeStore
    @MockkBean private lateinit var billingNewMandateStore: org.commonlink.service.BillingNewMandateStore
    @MockkBean private lateinit var qontoBillingClientService: org.commonlink.service.QontoBillingClientService
    @MockkBean private lateinit var associationSirenRules: org.commonlink.service.AssociationSirenRules
    @MockkBean private lateinit var objectMapper: ObjectMapper

    @Test
    fun contextLoads() {
    }
}
