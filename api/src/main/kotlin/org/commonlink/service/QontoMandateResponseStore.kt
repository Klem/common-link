package org.commonlink.service

import org.commonlink.entity.QontoMandateResponse
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.repository.QontoMandateResponseRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Keeps every raw Qonto response about a direct debit mandate (decision 7 of the SEPA mandate sprint), in its own
 * transaction: the evidence of what Qonto answered survives when the caller then fails and rolls back (a creation
 * whose response cannot be mapped, a webhook re-read that throws). A separate bean on purpose, since `REQUIRES_NEW` is
 * ignored on a `this.` call.
 *
 * Callers must store a response before taking a row lock on its mandate (or lock with `FOR NO KEY UPDATE`): the insert
 * here checks the foreign key to `direct_debit_mandates` with a `FOR KEY SHARE` lock, which a `FOR UPDATE` held by the
 * suspended outer transaction would block forever.
 */
@Service
class QontoMandateResponseStore(private val repository: QontoMandateResponseRepository) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of [QontoMandateResponse.receivedAt]; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Stores [body] exactly as received, committed at once whatever the caller does next.
     *
     * @param mandateId The mandate the response is about (`direct_debit_mandates.id`, committed beforehand).
     * @param kind What answered.
     * @param httpStatus HTTP status of the response; null for a webhook.
     * @param body Raw body, never parsed nor reformatted (it holds the IBAN in clear: never logged).
     * @return The stored response, with its id.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun record(mandateId: UUID, kind: QontoMandateResponseKind, httpStatus: Int?, body: String): QontoMandateResponse {
        val saved = repository.save(
            QontoMandateResponse(
                mandateId = mandateId,
                kind = kind,
                httpStatus = httpStatus,
                body = body,
                receivedAt = clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
        log.debug("Qonto {} response {} stored for mandate {}", kind, saved.id, mandateId)
        return saved
    }
}
