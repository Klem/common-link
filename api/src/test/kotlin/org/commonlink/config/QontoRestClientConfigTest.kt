package org.commonlink.config

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The real Qonto beans of [QontoRestClientConfig], against a throwaway HTTP server on the loopback interface (no
 * network): neither client follows a redirect, whatever the method (a redirect could carry the bearer token and the
 * staging token to another host), and the download client sends no Qonto header at all.
 */
class QontoRestClientConfigTest {

    private lateinit var server: HttpServer
    private val targetHits = AtomicInteger()
    private val headersSeen = ConcurrentHashMap<String, String>()

    private val props = QontoProperties(stagingToken = "staging-123")
    private val config = QontoRestClientConfig()

    private val base: String get() = "http://127.0.0.1:${server.address.port}"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/redirect") { exchange ->
            exchange.requestBody.readAllBytes()
            exchange.responseHeaders.add(HttpHeaders.LOCATION, "$base/target")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/target") { exchange ->
            targetHits.incrementAndGet()
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.createContext("/headers") { exchange ->
            exchange.requestHeaders.forEach { (name, values) -> headersSeen[name.lowercase()] = values.joinToString(",") }
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `API client - a redirect is never followed, on GET, POST nor PATCH`() {
        val client = config.qontoRestClient(props, RestClient.builder())

        val get = client.get().uri("$base/redirect").retrieve().toBodilessEntity()
        val post = client.post().uri("$base/redirect").body("{}").retrieve().toBodilessEntity()
        val patch = client.patch().uri("$base/redirect").body("{}").retrieve().toBodilessEntity()

        assertEquals(302, get.statusCode.value())
        assertEquals(302, post.statusCode.value())
        assertEquals(302, patch.statusCode.value())
        assertEquals(0, targetHits.get(), "the redirect target is never called")
    }

    @Test
    fun `download client - a redirect is never followed, and no Qonto header is sent`() {
        val client = config.qontoDownloadRestClient(props, RestClient.builder())

        val get = client.get().uri("$base/redirect").retrieve().toBodilessEntity()
        client.get().uri("$base/headers").retrieve().toBodilessEntity()

        assertEquals(302, get.statusCode.value())
        assertEquals(0, targetHits.get())
        assertNull(headersSeen["x-qonto-staging-token"], "no staging token towards the storage host")
        assertNull(headersSeen["authorization"], "no bearer token towards the storage host")
    }

    @Test
    fun `API client - the staging token and the user agent are sent`() {
        val client = config.qontoRestClient(props, RestClient.builder())

        client.get().uri("$base/headers").retrieve().toBodilessEntity()

        assertEquals("staging-123", headersSeen["x-qonto-staging-token"])
        assertEquals(QontoRestClientConfig.USER_AGENT, headersSeen["user-agent"])
    }
}
