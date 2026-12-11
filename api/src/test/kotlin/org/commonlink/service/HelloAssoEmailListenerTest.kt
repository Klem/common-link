package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.commonlink.entity.AssociationProfile
import org.commonlink.event.HelloAssoConnectionBrokenEvent
import org.commonlink.repository.AssociationProfileRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mail.MailSendException
import java.util.Optional
import java.util.UUID

/** Unit tests for [HelloAssoEmailListener]. Runs without Spring context. */
@ExtendWith(OutputCaptureExtension::class)
class HelloAssoEmailListenerTest {

    private val emailService: EmailService = mockk(relaxed = true)
    private val associationRepo: AssociationProfileRepository = mockk()
    private val listener = HelloAssoEmailListener(emailService, associationRepo, "https://app.common-link.test")

    private val associationId: UUID = UUID.randomUUID()
    private val profile: AssociationProfile = mockk()
    private val event = HelloAssoConnectionBrokenEvent(associationId)

    @BeforeEach
    fun setUp() {
        every { profile.name } returns "Les Restos du Coeur"
        every { profile.contactEmail } returns "contact@restos.org"
        every { associationRepo.findById(associationId) } returns Optional.of(profile)
    }

    @Test
    fun `sends the broken-link email with the collection tab link`() {
        listener.onConnectionBroken(event)

        verify(exactly = 1) {
            emailService.sendHelloAssoConnectionBroken(
                "Les Restos du Coeur",
                "contact@restos.org",
                "https://app.common-link.test/fr/dashboard/association/profile?tab=bank",
            )
        }
    }

    @Test
    fun `a sending failure is swallowed and logged without the exception message, which may carry the recipient address`(
        output: CapturedOutput,
    ) {
        every { emailService.sendHelloAssoConnectionBroken(any(), any(), any()) } throws
            MailSendException("Invalid Addresses: victim@example.org")

        assertDoesNotThrow { listener.onConnectionBroken(event) }

        assertThat(output.out).contains("Failed to send HelloAsso broken-link email", "MailSendException")
        assertThat(output.out).doesNotContain("victim@example.org")
    }
}
