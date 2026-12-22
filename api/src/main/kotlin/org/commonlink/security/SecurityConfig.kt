package org.commonlink.security

import jakarta.servlet.http.HttpServletResponse
import org.commonlink.entity.UserRole
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.header.writers.StaticHeadersWriter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * Spring Security configuration for the CommonLink API.
 *
 * Key security decisions:
 * - **Stateless sessions**: no HTTP session is created; authentication is entirely JWT-based.
 * - **CSRF disabled**: every state-changing route authenticates via `Authorization: Bearer`, never
 *   a cookie, except `/api/auth/refresh` — which reads the `cl-refresh` cookie instead. That one
 *   route cannot rely on Spring's CSRF filter (it runs before authentication is established) and
 *   is protected in [org.commonlink.controller.AuthController] by an explicit `Origin` header check
 *   instead (security audit 2026-10-06, finding #1).
 * - **CORS**: restricted to the configured `app.frontend-url` origin only.
 * - **Route-level authorization**: `/api/auth / **` and `/api/docs / **` are public; association and
 *   donor routes are role-gated; all other routes require a valid JWT.
 * - **BCrypt cost factor 12**: balances security (offline attack resistance) with login latency.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfig(
    private val jwtAuthenticationFilter: JwtAuthenticationFilter,
    private val userDetailsService: UserDetailsServiceImpl,
    @Value("\${app.frontend-url}") private val frontendUrl: String,
    @Value("\${springdoc.api-docs.enabled:true}") private val docsEnabled: Boolean
) {

    /**
     * Defines the HTTP security filter chain.
     *
     * Route access rules:
     * - `/api/auth / **`, `/api/docs / **` — public (no token required).
     * - `/api/association / **` — requires `ROLE_ASSOCIATION`.
     * - `/api/donor / **` — requires `ROLE_DONOR`.
     * - `/api/admin/qonto / **` — requires `ROLE_CURATOR` only (CommonLink's own Qonto connection).
     * - Everything else — requires any valid JWT (any role).
     *
     * [JwtAuthenticationFilter] is inserted before the standard
     * [UsernamePasswordAuthenticationFilter] so JWT auth runs first.
     */
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .cors { it.configurationSource(corsConfigurationSource()) }
            .authorizeHttpRequests { auth ->
                auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                auth.requestMatchers("/actuator/info").permitAll()
                auth.requestMatchers("/api/auth/**").permitAll()
                if (docsEnabled) auth.requestMatchers("/api/docs/**").permitAll()
                // Public widget and webhook endpoints — no JWT required
                auth.requestMatchers("/api/public/**").permitAll()
                auth.requestMatchers("/api/compliance/**").hasRole(UserRole.COMPLIANCE_OFFICER.name)
                auth.requestMatchers("/api/admin/onchain/**").hasAnyRole(UserRole.CURATOR.name, "ADMIN")
                auth.requestMatchers("/api/admin/verifications/**").hasAnyRole(UserRole.CURATOR.name, "ADMIN")
                auth.requestMatchers("/api/admin/associations/**").hasAnyRole(UserRole.CURATOR.name, "ADMIN")
                auth.requestMatchers("/api/admin/helloasso/**").hasAnyRole(UserRole.CURATOR.name, "ADMIN")
                // CommonLink's own Qonto connection: curators only (SEPA mandate sprint, decision n°31).
                auth.requestMatchers("/api/admin/qonto/**").hasRole(UserRole.CURATOR.name)
                auth.requestMatchers("/api/association/**").hasRole(UserRole.ASSOCIATION.toString())
                auth.requestMatchers("/api/mollie/**").hasRole(UserRole.ASSOCIATION.toString())
                // Campaign sub-resources (payouts, reporting, donor aggregates) are all
                // association-owned; explicit gate so a ROLE_DONOR token can't reach them —
                // previously fell through to authenticated() (security audit 2026-07-24, L1).
                auth.requestMatchers("/api/campaigns/**").hasRole(UserRole.ASSOCIATION.toString())
                auth.requestMatchers("/api/donor/**").hasRole(UserRole.DONOR.toString())
                auth.anyRequest().authenticated()
            }
            .headers { headers ->
                // nosniff and DENY are Spring Security defaults; declared explicitly so they are
                // visible at the place the policy is read, and so a future `headers {}` block cannot
                // silently drop them (security audit 2026-08-20, M9).
                headers.contentTypeOptions { }
                headers.frameOptions { it.deny() }
                // Only emitted on requests Spring sees as secure — hence
                // `server.forward-headers-strategy: framework` on the deployed profiles, without
                // which every request behind the Clever Cloud proxy looks like plain HTTP.
                headers.httpStrictTransportSecurity {
                    it.includeSubDomains(true).maxAgeInSeconds(HSTS_MAX_AGE_SECONDS)
                }
                headers.contentSecurityPolicy { it.policyDirectives(contentSecurityPolicy()) }
                // The API is never meant for search engines (SEO lot 2.5). Written by this chain's header filter, so it
                // is also on 401/403 responses and on every route (this is the only filter chain, nothing is ignored).
                headers.addHeaderWriter(StaticHeadersWriter("X-Robots-Tag", "noindex, nofollow"))
            }
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter::class.java)
            .addFilterAfter(ComplianceAccessLogFilter(), AuthorizationFilter::class.java)

            // === This is the key addition for clean 401 vs 403 ===
            .exceptionHandling { exceptions ->
                exceptions
                    // Missing / invalid / expired token → 401
                    .authenticationEntryPoint { _, response, _ ->
                        response.status = HttpServletResponse.SC_UNAUTHORIZED
                    }
                    // Authenticated but wrong role → 403
                    .accessDeniedHandler { _, response, _ ->
                        response.status = HttpServletResponse.SC_FORBIDDEN
                    }
            }

        return http.build()
    }

    /**
     * Content-Security-Policy for API responses.
     *
     * A JSON API and a handful of image endpoints need no scripts, styles or frames of their own, so
     * the baseline denies everything and forbids framing. It matters because those image endpoints
     * are public and return stored bytes: a document that manages to be interpreted from this origin
     * finds nothing it is allowed to load.
     *
     * When the OpenAPI UI is enabled (never in production) the policy is widened to what Swagger UI
     * needs — it is a real HTML page served from this origin. Blocking it would trade a working tool
     * for no security gain on an environment that publishes its own API documentation anyway.
     */
    private fun contentSecurityPolicy(): String = if (docsEnabled) {
        "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; " +
            "script-src 'self' 'unsafe-inline'; connect-src 'self'; font-src 'self' data:; " +
            "frame-ancestors 'none'; base-uri 'none'"
    } else {
        "default-src 'none'; frame-ancestors 'none'; base-uri 'none'"
    }

    /**
     * Configures CORS to allow requests only from the configured frontend URL.
     *
     * Credentials (`allowCredentials = true`) are enabled to support cookie-based flows
     * if they are introduced in the future. Exposed response headers (readable from JavaScript):
     * - `Authorization`, e.g. for token rotation;
     * - `Content-Disposition`, so a document downloaded through the API (e.g. the association
     *   re-downloading its own KYB document, `GET /api/association/documents/{id}/content`) is
     *   saved under its original file name;
     * - `X-Export-Id` and `X-Operation-Count`, sent with an accounting export file
     *   ([org.commonlink.controller.AccountingExportController]) so the front can refresh the history and toast the count.
     */
    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val config = CorsConfiguration()
        // `trimEnd('/')` like every other consumer of app.frontend-url (PayoutService,
        // ComplianceAlertEmailListener, PublicCampaignDirectoryService). Here it is not cosmetic:
        // allowedOrigins compares the Origin header as an exact string, and a browser never sends
        // a trailing slash. A value edited to end in `/` — harmless for every link built from it —
        // would match nothing, failing the preflight on /api/auth/refresh and logging every user
        // out on their next page load, with no code change to explain it.
        config.allowedOrigins = listOf(frontendUrl.trimEnd('/'))
        config.allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        config.allowedHeaders = listOf("Authorization", "Content-Type")
        config.exposedHeaders = listOf("Authorization", "Content-Disposition", "X-Export-Id", "X-Operation-Count")
        config.allowCredentials = true
        val source = UrlBasedCorsConfigurationSource()
        source.registerCorsConfiguration("/**", config)
        return source
    }

    /**
     * BCrypt password encoder with cost factor 12.
     *
     * Used when hashing passwords on registration and when verifying them on email/password login.
     */
    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(12)

    /**
     * DAO authentication provider wiring [UserDetailsServiceImpl] and the [passwordEncoder].
     *
     * Used by [AuthenticationManager] for form-based or programmatic authentication flows.
     */
    @Bean
    fun authenticationProvider(): DaoAuthenticationProvider {
        val provider = DaoAuthenticationProvider(userDetailsService)
        provider.setPasswordEncoder(passwordEncoder())
        return provider
    }

    /**
     * Exposes Spring's [AuthenticationManager] as a bean so it can be injected into services
     * that need to perform programmatic authentication (e.g. login via username/password).
     */
    @Bean
    fun authenticationManager(config: AuthenticationConfiguration): AuthenticationManager =
        config.authenticationManager

    private companion object {
        /** One year, the usual floor for an HSTS policy to be worth declaring. */
        const val HSTS_MAX_AGE_SECONDS = 31_536_000L
    }
}
