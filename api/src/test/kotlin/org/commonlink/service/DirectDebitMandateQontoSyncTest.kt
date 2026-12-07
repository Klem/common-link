package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.entity.DirectDebitMandateStatus.UNRECOGNISED
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import java.util.UUID

/**
 * [DirectDebitMandateQontoSync] on mocks: every Qonto answer is stored before it is applied (decision 7), an error
 * body is stored with its status before the exception goes on, `mandate_not_cancelable` becomes its own exception,
 * the client's mandates are read page by page within the limit, an undocumented status raises an alert, so does a
 * status a signed mandate cannot move to (audit B1: it stays `APPROVED`), and a 404
 * follows the rule decided on 04/12 (pending mandate closed, signed one kept, alert either way).
 */
class DirectDebitMandateQontoSyncTest {

    private val gateway = mockk<QontoGateway>()
    private val store = mockk<QontoMandateResponseStore>(relaxed = true)
    private val applier = mockk<DirectDebitMandateStateApplier>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
    private val sync = DirectDebitMandateQontoSync(gateway, store, applier, alertProvider)

    private val mandateId = UUID.randomUUID()

    private fun qonto(id: String = "q-1", status: String = "pending_signature", signUrl: String? = "https://pay.qonto.com/mandates/q-1") =
        QontoMandate(id, "cl-1", "RUM-1", status, null, signUrl, null)

    private fun page(body: String, nextPage: Int?, vararg mandates: QontoMandate) =
        QontoMandatePage(QontoRawResponse(200, body), mandates.toList(), nextPage)

    @Test
    fun `create - the 201 answer is stored as CREATE before it is applied`() {
        val created = qonto()
        every { gateway.createMandate("at", "cl-1") } returns QontoMandateResult(QontoRawResponse(201, "{created}"), created)
        every { applier.apply(mandateId, created) } returns DirectDebitMandateTransition(mandateId, REQUESTED, PENDING_SIGNATURE)

        assertSame(created, sync.create(mandateId, "cl-1", "at"))

        verifyOrder {
            store.record(mandateId, QontoMandateResponseKind.CREATE, 201, "{created}")
            applier.apply(mandateId, created)
        }
    }

    @Test
    fun `create refused with a body - the body is stored with its status, nothing applied, the exception goes on`() {
        every { gateway.createMandate("at", "cl-1") } throws
            QontoRequestRefusedException("POST /v2/sepa/direct_debit_mandates", 422, "invalid", "{error}")

        assertThrows<QontoRequestRefusedException> { sync.create(mandateId, "cl-1", "at") }

        verify { store.record(mandateId, QontoMandateResponseKind.CREATE, 422, "{error}") }
        verify(exactly = 0) { applier.apply(any(), any()) }
    }

    @Test
    fun `no answer or no body - nothing stored, the exception goes on`() {
        every { gateway.createMandate("at", "cl-1") } throws QontoUnavailableException("POST /v2/sepa/direct_debit_mandates")
        every { gateway.getMandate("at", "q-1") } throws QontoUnauthorizedException("GET /v2/sepa/direct_debit_mandates/{id}", 401)

        assertThrows<QontoUnavailableException> { sync.create(mandateId, "cl-1", "at") }
        assertThrows<QontoUnauthorizedException> { sync.reRead(mandateId, "q-1", "at") }

        verify(exactly = 0) { store.record(any(), any(), any(), any()) }
    }

    @Test
    fun `re-read - stored as READ, then applied, the transition returned`() {
        val read = qonto(status = "approved", signUrl = null)
        every { gateway.getMandate("at", "q-1") } returns QontoMandateResult(QontoRawResponse(200, "{read}"), read)
        every { applier.apply(mandateId, read) } returns DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, APPROVED)

        val (mandate, transition) = sync.reRead(mandateId, "q-1", "at")

        assertSame(read, mandate)
        assertEquals(APPROVED, transition.to)
        verifyOrder {
            store.record(mandateId, QontoMandateResponseKind.READ, 200, "{read}")
            applier.apply(mandateId, read)
        }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `cancel - the answer is stored as CANCEL, then the mandate is re-read for its status`() {
        val read = qonto(status = "canceled", signUrl = null)
        every { gateway.cancelMandate("at", "q-1") } returns QontoRawResponse(200, "{}")
        every { gateway.getMandate("at", "q-1") } returns QontoMandateResult(QontoRawResponse(200, "{read}"), read)
        every { applier.apply(mandateId, read) } returns DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, CANCELED)

        assertEquals(CANCELED, sync.cancel(mandateId, "q-1", "at").to)

        verifyOrder {
            store.record(mandateId, QontoMandateResponseKind.CANCEL, 200, "{}")
            store.record(mandateId, QontoMandateResponseKind.READ, 200, "{read}")
            applier.apply(mandateId, read)
        }
    }

    @Test
    fun `cancel refused as mandate_not_cancelable - body stored, own exception, no re-read`() {
        every { gateway.cancelMandate("at", "q-1") } throws QontoRequestRefusedException(
            "POST /v2/sepa/direct_debit_mandates/{id}/cancel", 422, "mandate_not_cancelable", "{not cancelable}",
        )

        assertThrows<DirectDebitMandateNotCancelableException> { sync.cancel(mandateId, "q-1", "at") }

        verify { store.record(mandateId, QontoMandateResponseKind.CANCEL, 422, "{not cancelable}") }
        verify(exactly = 0) { gateway.getMandate(any(), any()) }
    }

    @Test
    fun `cancel refused for another reason - the Qonto exception goes on`() {
        every { gateway.cancelMandate("at", "q-1") } throws
            QontoRequestRefusedException("POST /v2/sepa/direct_debit_mandates/{id}/cancel", 403, "forbidden", "{forbidden}")

        assertThrows<QontoRequestRefusedException> { sync.cancel(mandateId, "q-1", "at") }
        verify(exactly = 0) { gateway.getMandate(any(), any()) }
        verify(exactly = 0) { applier.markVanished(any()) }
    }

    @Test
    fun `re-read answering 404 on a pending mandate - body stored as READ, mandate closed, alert, closed exception`() {
        every { gateway.getMandate("at", "q-1") } throws
            QontoRequestRefusedException("GET /v2/sepa/direct_debit_mandates/{id}", 404, "not_found", "{nf}")
        every { applier.markVanished(mandateId) } returns DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, UNRECOGNISED)

        val ex = assertThrows<DirectDebitMandateVanishedException> { sync.reRead(mandateId, "q-1", "at") }

        assertTrue(ex.closed)
        verifyOrder {
            store.record(mandateId, QontoMandateResponseKind.READ, 404, "{nf}")
            applier.markVanished(mandateId)
            alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "direct debit mandate $mandateId", any())
        }
        verify(exactly = 0) { applier.apply(any(), any()) }
    }

    @Test
    fun `re-read answering 404 on a signed mandate - no state change, alert only`() {
        every { gateway.getMandate("at", "q-1") } throws
            QontoRequestRefusedException("GET /v2/sepa/direct_debit_mandates/{id}", 404, "not_found", "{nf}")
        every { applier.markVanished(mandateId) } returns DirectDebitMandateTransition(mandateId, APPROVED, APPROVED)

        val ex = assertThrows<DirectDebitMandateVanishedException> { sync.reRead(mandateId, "q-1", "at") }

        assertFalse(ex.closed)
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "direct debit mandate $mandateId", any()) }
        verify(exactly = 0) { applier.apply(any(), any()) }
    }

    @Test
    fun `cancel answering 404 - body stored as CANCEL, same rule as a re-read, no re-read`() {
        every { gateway.cancelMandate("at", "q-1") } throws
            QontoRequestRefusedException("POST /v2/sepa/direct_debit_mandates/{id}/cancel", 404, "not_found", "{nf}")
        every { applier.markVanished(mandateId) } returns DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, UNRECOGNISED)

        assertTrue(assertThrows<DirectDebitMandateVanishedException> { sync.cancel(mandateId, "q-1", "at") }.closed)

        verify { store.record(mandateId, QontoMandateResponseKind.CANCEL, 404, "{nf}") }
        verify(exactly = 0) { gateway.getMandate(any(), any()) }
    }

    @Test
    fun `list - page after page until no next page, each page stored as READ`() {
        every { gateway.listMandates("at", "cl-1", 1) } returns page("{p1}", 2, qonto("q-1"))
        every { gateway.listMandates("at", "cl-1", 2) } returns page("{p2}", null, qonto("q-2"), qonto("q-3"))

        assertEquals(listOf("q-1", "q-2", "q-3"), sync.listForClient(mandateId, "cl-1", "at").map { it.id })

        verifyOrder {
            store.record(mandateId, QontoMandateResponseKind.READ, 200, "{p1}")
            store.record(mandateId, QontoMandateResponseKind.READ, 200, "{p2}")
        }
        verify(exactly = 0) { applier.apply(any(), any()) }
    }

    @Test
    fun `list - stops after the page limit even when Qonto announces more`() {
        every { gateway.listMandates("at", "cl-1", any()) } answers { page("{p}", thirdArg<Int>() + 1, qonto("q-${thirdArg<Int>()}")) }

        assertEquals(DirectDebitMandateQontoSync.MAX_LIST_PAGES, sync.listForClient(mandateId, "cl-1", "at").size)

        verify(exactly = DirectDebitMandateQontoSync.MAX_LIST_PAGES) { gateway.listMandates("at", "cl-1", any()) }
        verify(exactly = 0) { gateway.listMandates("at", "cl-1", DirectDebitMandateQontoSync.MAX_LIST_PAGES + 1) }
    }

    @Test
    fun `adopt - applies without a new call`() {
        val orphan = qonto("q-orphan")
        every { applier.apply(mandateId, orphan) } returns DirectDebitMandateTransition(mandateId, REQUESTED, PENDING_SIGNATURE)

        assertEquals(PENDING_SIGNATURE, sync.adopt(mandateId, orphan).to)
        verify(exactly = 0) { store.record(any(), any(), any(), any()) }
    }

    @Test
    fun `a signed mandate read with a status it cannot move to stays APPROVED and raises an alert`() {
        listOf("declined", "pending_signature", "signed", "suspended").forEach { status ->
            val read = qonto(status = status, signUrl = null)
            every { gateway.getMandate("at", "q-1") } returns QontoMandateResult(QontoRawResponse(200, "{$status}"), read)
            every { applier.apply(mandateId, read) } returns DirectDebitMandateTransition(mandateId, APPROVED, APPROVED)

            assertFalse(sync.reRead(mandateId, "q-1", "at").second.changed)

            verify(exactly = 1) {
                alerts.reportForSubject(
                    TechnicalAlertKind.QONTO_MANDATE_STATUS_UNRECOGNISED,
                    "direct debit mandate $mandateId",
                    "Qonto status: $status; signed mandate kept APPROVED",
                )
            }
        }
    }

    @Test
    fun `a signed mandate read approved again, or canceled, raises no status alert`() {
        val approved = qonto(status = "approved", signUrl = null)
        val canceled = qonto(status = "canceled", signUrl = null)
        every { gateway.getMandate("at", "q-1") } returnsMany listOf(
            QontoMandateResult(QontoRawResponse(200, "{approved}"), approved),
            QontoMandateResult(QontoRawResponse(200, "{canceled}"), canceled),
        )
        every { applier.apply(mandateId, approved) } returns DirectDebitMandateTransition(mandateId, APPROVED, APPROVED)
        every { applier.apply(mandateId, canceled) } returns DirectDebitMandateTransition(mandateId, APPROVED, CANCELED)

        sync.reRead(mandateId, "q-1", "at")
        assertEquals(CANCELED, sync.reRead(mandateId, "q-1", "at").second.to)

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `an undocumented status closing the mandate raises an alert, once`() {
        val odd = qonto(status = "signed", signUrl = null)
        every { gateway.getMandate("at", "q-1") } returns QontoMandateResult(QontoRawResponse(200, "{odd}"), odd)
        every { applier.apply(mandateId, odd) } returnsMany listOf(
            DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, UNRECOGNISED),
            DirectDebitMandateTransition(mandateId, UNRECOGNISED, UNRECOGNISED),
        )

        sync.reRead(mandateId, "q-1", "at")
        sync.reRead(mandateId, "q-1", "at")

        verify(exactly = 1) {
            alerts.reportForSubject(
                TechnicalAlertKind.QONTO_MANDATE_STATUS_UNRECOGNISED,
                "direct debit mandate $mandateId",
                "Qonto status: signed",
            )
        }
    }
}
