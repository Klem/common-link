package org.commonlink.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient

/**
 * Builds the [RestClient] used to talk to Qonto ([org.commonlink.service.QontoClient]): connect and read timeouts
 * ([QontoProperties.connectTimeout], [QontoProperties.readTimeout]) and the headers sent on every call.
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
    }

    /**
     * @param props Qonto configuration supplying the timeouts and the staging token.
     * @param builder The application's builder, cloned so that the timeouts stay Qonto's.
     * @return the client of every Qonto call, timeouts and headers set.
     */
    @Bean("qontoRestClient")
    fun qontoRestClient(props: QontoProperties, builder: RestClient.Builder): RestClient {
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(props.connectTimeout)
            setReadTimeout(props.readTimeout)
        }
        return withQontoHeaders(builder.clone().requestFactory(requestFactory), props).build()
    }
}
