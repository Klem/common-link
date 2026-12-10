package org.commonlink.repository

import org.commonlink.entity.BillingDebitReminder
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Reminder e-mails of the debits ([BillingDebitReminder], billing sprint F5, C86). Written by native statements only:
 * the primary key (association, date) makes « one e-mail per association and date » hold across instances. Each
 * statement commits on its own (`@Transactional` here: the caller holds no transaction around the SMTP call).
 */
interface BillingDebitReminderRepository : JpaRepository<BillingDebitReminder, BillingDebitReminder.Key> {

    /** Writes the reminder row of [associationId] on [collectionDate] unless it exists. Returns 1 when written. */
    @Transactional
    @Modifying
    @Query(
        value = """
            INSERT INTO billing_debit_reminders (association_id, collection_date, created_at)
            VALUES (:associationId, :collectionDate, :now)
            ON CONFLICT (association_id, collection_date) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("associationId") associationId: UUID,
        @Param("collectionDate") collectionDate: LocalDate,
        @Param("now") now: Instant,
    ): Int

    /**
     * Takes the unsent reminder of [associationId] on [collectionDate] for its sending: lease [now], unless another
     * instance holds a lease that ends after [cutoff]. Returns 0 when already sent or held.
     */
    @Transactional
    @Modifying
    @Query(
        value = """
            UPDATE billing_debit_reminders
            SET claimed_at = :now
            WHERE association_id = :associationId AND collection_date = :collectionDate AND sent_at IS NULL
              AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claim(
        @Param("associationId") associationId: UUID,
        @Param("collectionDate") collectionDate: LocalDate,
        @Param("now") now: Instant,
        @Param("cutoff") cutoff: Instant,
    ): Int

    /** Records that the reminder left at [now], listing [invoiceCount] invoices; lease cleared. */
    @Transactional
    @Modifying
    @Query(
        value = """
            UPDATE billing_debit_reminders
            SET sent_at = :now, invoice_count = :invoiceCount, claimed_at = NULL
            WHERE association_id = :associationId AND collection_date = :collectionDate AND sent_at IS NULL
        """,
        nativeQuery = true,
    )
    fun markSent(
        @Param("associationId") associationId: UUID,
        @Param("collectionDate") collectionDate: LocalDate,
        @Param("now") now: Instant,
        @Param("invoiceCount") invoiceCount: Int,
    ): Int

    /** Clears the lease of an unsent reminder (the e-mail failed: retried at the next pass). */
    @Transactional
    @Modifying
    @Query(
        value = """
            UPDATE billing_debit_reminders
            SET claimed_at = NULL
            WHERE association_id = :associationId AND collection_date = :collectionDate AND sent_at IS NULL
        """,
        nativeQuery = true,
    )
    fun release(@Param("associationId") associationId: UUID, @Param("collectionDate") collectionDate: LocalDate): Int
}
