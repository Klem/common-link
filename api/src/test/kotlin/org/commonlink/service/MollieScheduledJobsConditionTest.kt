package org.commonlink.service

import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.commonlink.repository.DonationRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.core.io.ClassPathResource

/**
 * Guards EXP-15: the three Mollie scheduled jobs ([MollieOnboardingSyncScheduler],
 * [MolliePaymentReconciler], [MollieTokenRefreshScheduler]) are off since the switch to HelloAsso.
 *
 * Each bean exists only when its `enabled` key is explicitly `true` (a missing key means off), and
 * every profile file states `enabled: false` so the choice is visible where it is configured.
 */
class MollieScheduledJobsConditionTest {

    private val runner = ApplicationContextRunner()
        .withBean(MollieOnboardingSyncExecutor::class.java, { mockk<MollieOnboardingSyncExecutor>(relaxed = true) })
        .withBean(MollieTokenRefreshExecutor::class.java, { mockk<MollieTokenRefreshExecutor>(relaxed = true) })
        .withBean(DonationRepository::class.java, { mockk<DonationRepository>(relaxed = true) })
        .withBean(MollieWebhookService::class.java, { mockk<MollieWebhookService>(relaxed = true) })
        .withBean(TechnicalAlertService::class.java, { mockk<TechnicalAlertService>(relaxed = true) })
        .withUserConfiguration(
            MollieOnboardingSyncScheduler::class.java,
            MolliePaymentReconciler::class.java,
            MollieTokenRefreshScheduler::class.java,
        )

    @Test
    fun `no Mollie job bean exists when the enabled keys are absent`() {
        runner.run { ctx ->
            assertThat(ctx).hasNotFailed()
            assertThat(ctx).doesNotHaveBean(MollieOnboardingSyncScheduler::class.java)
            assertThat(ctx).doesNotHaveBean(MolliePaymentReconciler::class.java)
            assertThat(ctx).doesNotHaveBean(MollieTokenRefreshScheduler::class.java)
        }
    }

    @Test
    fun `no Mollie job bean exists when the enabled keys are false`() {
        runner.withPropertyValues(*ALL_KEYS.map { "$it=false" }.toTypedArray()).run { ctx ->
            assertThat(ctx).hasNotFailed()
            assertThat(ctx).doesNotHaveBean(MollieOnboardingSyncScheduler::class.java)
            assertThat(ctx).doesNotHaveBean(MolliePaymentReconciler::class.java)
            assertThat(ctx).doesNotHaveBean(MollieTokenRefreshScheduler::class.java)
        }
    }

    @Test
    fun `each Mollie job comes back when its enabled key is true`() {
        runner.withPropertyValues(*ALL_KEYS.map { "$it=true" }.toTypedArray()).run { ctx ->
            assertThat(ctx).hasNotFailed()
            assertThat(ctx).hasSingleBean(MollieOnboardingSyncScheduler::class.java)
            assertThat(ctx).hasSingleBean(MolliePaymentReconciler::class.java)
            assertThat(ctx).hasSingleBean(MollieTokenRefreshScheduler::class.java)
        }
    }

    @Test
    fun `onboarding sweep switch is independent of disable-onboarding-sync`() {
        // disable-onboarding-sync=false (prod) must not bring the sweep back: it also gates the forced refresh.
        runner.withPropertyValues("app.mollie.connect.disable-onboarding-sync=false").run { ctx ->
            assertThat(ctx).doesNotHaveBean(MollieOnboardingSyncScheduler::class.java)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["application.yml", "application-staging.yml", "application-prod.yml"])
    fun `every profile file disables the three Mollie jobs explicitly`(file: String) {
        val props = YamlPropertiesFactoryBean().apply { setResources(ClassPathResource(file)) }.getObject()!!
        ALL_KEYS.forEach { key -> assertThat(props.getProperty(key)).describedAs("$file $key").isEqualTo("false") }
    }

    private companion object {
        val ALL_KEYS = listOf(
            "app.mollie.connect.onboarding-sync.enabled",
            "app.mollie.reconciler.enabled",
            "app.mollie.connect.token-refresh.enabled",
        )
    }
}
