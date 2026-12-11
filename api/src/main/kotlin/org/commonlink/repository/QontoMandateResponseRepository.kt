package org.commonlink.repository

import org.commonlink.entity.QontoMandateResponse
import org.springframework.data.repository.Repository
import java.util.UUID

/**
 * Raw Qonto responses about mandates ([QontoMandateResponse]). Extends [Repository], not `JpaRepository`, on purpose:
 * it exposes inserting and reading only, so no code path can modify or delete a stored response.
 */
interface QontoMandateResponseRepository : Repository<QontoMandateResponse, UUID> {

    /** Inserts [response]. */
    fun save(response: QontoMandateResponse): QontoMandateResponse

    /** The responses about a mandate, in reception order (index `idx_qonto_mandate_responses_mandate_received`). */
    fun findByMandateIdOrderByReceivedAtAsc(mandateId: UUID): List<QontoMandateResponse>
}
