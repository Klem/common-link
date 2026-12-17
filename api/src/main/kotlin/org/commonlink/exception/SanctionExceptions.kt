package org.commonlink.exception

/**
 * The downloaded asset-freeze publication cannot be trusted (empty, undated, stale, dated in the future, or removing too
 * many measures): nothing was applied, the stored register is unchanged. Raised by the scheduled synchronisation only,
 * never by an HTTP request.
 */
class SanctionPublicationRejectedException(message: String) : RuntimeException(message)
