package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandateDocument
import org.springframework.data.repository.Repository
import java.util.UUID

/**
 * PDFs of signed SEPA direct debit mandates ([DirectDebitMandateDocument]). Extends [Repository], not `JpaRepository`,
 * on purpose: saving and reading only, so no code path can delete a mandate's document.
 */
interface DirectDebitMandateDocumentRepository : Repository<DirectDebitMandateDocument, UUID> {

    /** Inserts or updates [document]. */
    fun save(document: DirectDebitMandateDocument): DirectDebitMandateDocument

    /** The document of mandate [mandateId], if any (index `uq_direct_debit_mandate_documents_mandate`). */
    fun findByMandateId(mandateId: UUID): DirectDebitMandateDocument?

    /** Whether mandate [mandateId] has its document, without loading the PDF (index `uq_direct_debit_mandate_documents_mandate`). */
    fun existsByMandateId(mandateId: UUID): Boolean
}
