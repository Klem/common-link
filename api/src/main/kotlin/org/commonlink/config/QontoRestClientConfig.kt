package org.commonlink.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient

/**
 * Builds the [RestClient]s used to talk to Qonto ([org.commonlink.service.QontoClient]): connect and read timeouts
 * ([QontoProperties.connectTimeout], [QontoProperties.readTimeout]) and the headers sent on every API call.
 *
 * Both run on the JDK HTTP client (HTTP/1.1): `PATCH /v2/clients/{id}` needs a client that knows the `PATCH` method,
 * which `HttpURLConnection` (the former `SimpleClientHttpRequestFactory`) refuses. Neither follows a redirect: Qonto's
 * API does not redirect, and following one could resend the bearer token and the staging token to another host (the
 * former factory followed them on GET only). A 3xx answer ends as Qonto unavailable or unreadable.
 *
 * A separate bean, as for Bridge ([BridgeRestClientConfig]): tests build their own client on a builder bound to a
 * `MockRestServiceServer` (through [withQontoHeaders], so the headers stay under test) and never see the timeouts,
 * which would replace the simulated server's request factory.
 */
@Configuration
class QontoRestClientConfig {

    companion object {
        /** Identifies CommonLink to Qonto on every request. */
        const val USER_AGENT = "CommonLink/1.0 (+https://www.common-link.org)"

        /** Sandbox-only header carrying [QontoProperties.stagingToken]; case-sensitive as written by Qonto. */
        const val STAGING_TOKEN_HEADER = "X-Qonto-Staging-Token"

        /**
         * Adds the headers of every Qonto call to [builder]: `User-Agent`, and `X-Qonto-Staging-Token` when
         * [QontoProperties.stagingToken] is set (sandbox; token endpoint included, which can otherwise answer a 302 to
         * the Developer Portal instead of JSON).
         */
        fun withQontoHeaders(builder: RestClient.Builder, props: QontoProperties): RestClient.Builder =
            builder.defaultHeaders { headers ->
                headers.set(HttpHeaders.USER_AGENT, USER_AGENT)
                if (props.stagingToken.isNotBlank()) headers.set(STAGING_TOKEN_HEADER, props.stagingToken)
            }

        /** A JDK request factory with Qonto's timeouts, HTTP/1.1, never following a redirect. */
        private fun requestFactory(props: QontoProperties): JdkClientHttpRequestFactory {
            val httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
            return JdkClientHttpRequestFactory(httpClient).apply { setReadTimeout(props.readTimeout) }
        }
    }

    /**
     * @param props Qonto configuration supplying the timeouts and the staging token.
     * @param builder The application's builder, cloned so that the timeouts stay Qonto's.
     * @return the client of every Qonto API call, timeouts and headers set, no redirect followed.
     */
    @Bean("qontoRestClient")
    fun qontoRestClient(props: QontoProperties, builder: RestClient.Builder): RestClient =
        withQontoHeaders(builder.clone().requestFactory(requestFactory(props)), props).build()

    /**
     * @param props Qonto configuration supplying the timeouts.
     * @param builder The application's builder, cloned.
     * @return the client that downloads an attachment from its pre-signed link (another host than the API): **no**
     *   default header at all, so neither a bearer token nor the staging token can ever reach the storage host; no
     *   redirect followed.
     */
    @Bean("qontoDownloadRestClient")
    fun qontoDownloadRestClient(props: QontoProperties, builder: RestClient.Builder): RestClient =
        builder.clone().requestFactory(requestFactory(props)).build()
}
