package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `X-Qonto-Signature` verification. The vector is the one of Qonto's webhook setup guide
 * (https://docs.qonto.com/guides/webhooks/setup.md, read 2026-12-03): body `{"test":"data"}`, secret `test-secret`,
 * header `t=1704110400,v1=56aff06d…3805`.
 */
class QontoWebhookSignatureVerifierTest {

    private val verifier = QontoWebhookSignatureVerifier()

    private val body = """{"test":"data"}""".toByteArray()
    private val secret = "test-secret"
    private val signature = "56aff06dc227db80d6568a5070f912c601c31f20451745d257cbc0b5dfa93805"
    private val header = "t=1704110400,v1=$signature"

    @Test
    fun `accepts the documented test vector`() {
        assertTrue(verifier.isValid(body, header, secret))
    }

    @Test
    fun `accepts the header with spaces and the fields in another order`() {
        assertTrue(verifier.isValid(body, "v1=$signature, t=1704110400", secret))
    }

    @Test
    fun `rejects when no secret is stored, even with a valid header`() {
        assertFalse(verifier.isValid(body, header, null))
        assertFalse(verifier.isValid(body, header, ""))
    }

    @Test
    fun `rejects a missing or empty header`() {
        assertFalse(verifier.isValid(body, null, secret))
        assertFalse(verifier.isValid(body, "", secret))
    }

    @Test
    fun `rejects a header without timestamp or without v1`() {
        assertFalse(verifier.isValid(body, "v1=$signature", secret))
        assertFalse(verifier.isValid(body, "t=1704110400", secret))
        assertFalse(verifier.isValid(body, "t=1704110400,v0=$signature", secret))
    }

    @Test
    fun `rejects a modified body, another timestamp or another secret`() {
        assertFalse(verifier.isValid("""{"test":"datA"}""".toByteArray(), header, secret))
        assertFalse(verifier.isValid(body, "t=1704110401,v1=$signature", secret))
        assertFalse(verifier.isValid(body, header, "other-secret"))
    }
}
