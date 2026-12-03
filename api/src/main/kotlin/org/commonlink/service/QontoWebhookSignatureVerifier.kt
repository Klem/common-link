package org.commonlink.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Verifies the `X-Qonto-Signature` header Qonto attaches to every webhook (decision n°29 of the SEPA mandate sprint).
 *
 * Format `t=<timestamp>,v1=<signature>`: `v1` is the HMAC-SHA256, in lowercase hex, of `<timestamp>.<raw body>` keyed
 * with the subscription's secret (Qonto's documented test vector is covered by the tests).
 *
 * - **No secret → rejected.** Unlike Bridge's verifier, a missing secret never lets a webhook through. The receiver
 *   (sprint step S3, not built yet) must refuse an unsigned or badly signed webhook and re-read nothing (sprint invariant).
 * - **No window on `t`**: Qonto documents none and retries for several days. This is safe only because the S3 receiver
 *   will treat every webhook as a trigger to re-read the object at Qonto, so a replayed genuine webhook changes nothing.
 * - Comparison in constant time; only the `v1` scheme is accepted.
 */
@Service
class QontoWebhookSignatureVerifier {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * @param rawBody The exact bytes Qonto sent, unmodified (the signature covers the raw body).
     * @param signatureHeader Value of `X-Qonto-Signature`, or null when absent.
     * @param secret The subscription's secret, or null when none is stored.
     * @return true only when a secret is known and the header's `v1` matches `HMAC-SHA256(secret, t + "." + body)`.
     */
    fun isValid(rawBody: ByteArray, signatureHeader: String?, secret: String?): Boolean {
        if (secret.isNullOrBlank()) {
            log.warn("Qonto webhook rejected: no webhook secret stored")
            return false
        }
        if (signatureHeader.isNullOrBlank()) {
            log.warn("Qonto webhook rejected: missing X-Qonto-Signature header")
            return false
        }
        val parts = signatureHeader.split(",").mapNotNull { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2) kv[0].trim() to kv[1].trim() else null
        }
        val timestamp = parts.firstOrNull { it.first == TIMESTAMP_KEY }?.second
        val presented = parts.filter { it.first == SCHEME }.map { it.second }
        if (timestamp.isNullOrEmpty() || presented.isEmpty()) {
            log.warn("Qonto webhook rejected: X-Qonto-Signature lacks t or {}", SCHEME)
            return false
        }
        val expected = sign(timestamp, rawBody, secret)
        val ok = presented.any { MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), it.lowercase().toByteArray(Charsets.US_ASCII)) }
        if (!ok) log.warn("Qonto webhook rejected: signature mismatch")
        return ok
    }

    /** Lowercase hex HMAC-SHA256 of `<timestamp>.<raw body>` keyed with [secret]. */
    private fun sign(timestamp: String, rawBody: ByteArray, secret: String): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), ALGORITHM))
        mac.update("$timestamp.".toByteArray(Charsets.UTF_8))
        return mac.doFinal(rawBody).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TIMESTAMP_KEY = "t"
        const val SCHEME = "v1"
        const val ALGORITHM = "HmacSHA256"
    }
}
