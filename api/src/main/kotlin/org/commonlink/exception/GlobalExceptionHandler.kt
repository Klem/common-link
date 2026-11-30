package org.commonlink.exception

import jakarta.servlet.http.HttpServletRequest
import org.commonlink.service.TechnicalAlertKind
import org.commonlink.service.TechnicalAlertService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * Centralised exception-to-HTTP-response mapping for all controllers.
 *
 * All responses follow the RFC 9457 Problem Detail format ([ProblemDetail]).
 * Token-related errors include a machine-readable `code` property so the frontend
 * can branch without parsing the human-readable `detail` string.
 *
 * The catch-all [handleGeneric] logs the full stack trace at ERROR level, which is
 * intentionally not exposed to the client to avoid information leakage.
 *
 * ## Which failures reach a developer
 * Most handlers below map a *user* mistake — a wrong password, a stale campaign state, a missing
 * resource — and are logged, at most, at WARN. A minority mean the platform itself is broken and
 * nobody would find out from a 500 body: those additionally call [TechnicalAlertService], which
 * owns the throttling and the e-mail. Three are reported on first occurrence ([handleGeneric],
 * [handleMolliePayment], [handleBadGateway]); two are reported only as a *rate*
 * ([handleAccessDenied], [handleRateLimit]), because one occurrence of either is ordinary traffic
 * and a burst is a probe. Adding an alert to any other handler means volunteering to be paged by
 * normal user behaviour.
 *
 * ## Logging levels
 * Client-caused outcomes are DEBUG or WARN, server-caused ones are ERROR. The distinction is what
 * makes an ERROR-level log watch meaningful: a 422 on a campaign form must never sit at the same
 * level as an unreachable payment gateway.
 *
 * @property technicalAlertServiceProvider Alerting collaborator, resolved lazily and optionally.
 *   `@RestControllerAdvice` beans are loaded into every `@WebMvcTest` slice, and none of those
 *   slices declares an alerting bean; an [ObjectProvider] lets the handler keep working — silently,
 *   without alerts — in a slice, instead of forcing a mock into twenty-odd unrelated tests.
 */
@RestControllerAdvice
class GlobalExceptionHandler(
    private val technicalAlertServiceProvider: ObjectProvider<TechnicalAlertService>,
) : ResponseEntityExceptionHandler() {

    private val appLogger = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)

    /**
     * Overrides the default 400 handler for `@Valid` / `@Validated` failures.
     *
     * Returns HTTP 422 instead of 400, with a list of field-level error messages under
     * the `errors` property. This gives the frontend enough detail to highlight specific
     * form fields without returning a generic bad-request response.
     */
    // Override parent's 400 handler → return 422 with field-level errors instead
    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        val errors = ex.bindingResult.fieldErrors.map { "${it.field}: ${it.defaultMessage}" }
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, "Validation failed")
        problem.setProperty("errors", errors)
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(problem)
    }

    /**
     * Handles [IllegalArgumentException] (malformed UUIDs, invalid enum values, etc.) (HTTP 400).
     *
     * The exception message is logged server-side but never sent to the client to avoid
     * leaking internal details such as UUID parse error messages. It often echoes a raw query
     * parameter (`Invalid sort: …`), so it is logged through [loggable]: a CR/LF in the value
     * cannot forge a log line.
     */
    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ResponseEntity<ProblemDetail> {
        appLogger.warn("Bad request — illegal argument: {}", loggable(ex.message))
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Bad Request")
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(problem)
    }

    /**
     * Handles [PasswordNotSetException] with a machine-readable `code: PASSWORD_NOT_SET` property (HTTP 401).
     *
     * The frontend uses this code to offer the user a "set password" or alternative login flow.
     */
    @ExceptionHandler(PasswordNotSetException::class)
    fun handlePasswordNotSet(ex: PasswordNotSetException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Password not set")
        problem.setProperty("code", "PASSWORD_NOT_SET")
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem)
    }

    /**
     * Handles [EmailNotVerifiedException] with a machine-readable `code: EMAIL_NOT_VERIFIED` property (HTTP 401).
     *
     * The frontend uses this code to tell the user their email is unverified rather than
     * mislabelling it as a wrong password.
     */
    @ExceptionHandler(EmailNotVerifiedException::class)
    fun handleEmailNotVerified(ex: EmailNotVerifiedException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Email not verified")
        problem.setProperty("code", "EMAIL_NOT_VERIFIED")
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem)
    }

    /**
     * Handles [TokenExpiredException] with a `code: TOKEN_EXPIRED` property (HTTP 401).
     *
     * The frontend uses this code to automatically attempt a token refresh before retrying.
     */
    @ExceptionHandler(TokenExpiredException::class)
    fun handleTokenExpired(ex: TokenExpiredException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Token expired")
        problem.setProperty("code", "TOKEN_EXPIRED")
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem)
    }

    /**
     * Handles [InvalidTokenException] with a `code: TOKEN_INVALID` property (HTTP 401).
     */
    @ExceptionHandler(InvalidTokenException::class)
    fun handleInvalidToken(ex: InvalidTokenException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Invalid token")
        problem.setProperty("code", "TOKEN_INVALID")
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem)
    }

    /**
     * Handles general [AuthException] (wrong credentials, missing account, etc.) (HTTP 401).
     */
    @ExceptionHandler(AuthException::class)
    fun handleAuth(ex: AuthException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Authentication required")
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem)
    }

    /**
     * Handles [UserNotFoundException] (HTTP 404).
     */
    @ExceptionHandler(UserNotFoundException::class)
    fun handleUserNotFound(ex: UserNotFoundException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.message ?: "User not found")
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem)
    }

    /**
     * Handles [ConflictException], e.g. duplicate email on registration (HTTP 409).
     */
    @ExceptionHandler(ConflictException::class)
    fun handleConflict(ex: ConflictException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Conflict")
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [LegalDocumentVersionOutdatedException] with a `code: LEGAL_VERSION_OUTDATED` property
     * (HTTP 409): the client reloads the CGU/CGV text and asks for acceptance again.
     */
    @ExceptionHandler(LegalDocumentVersionOutdatedException::class)
    fun handleLegalDocumentVersionOutdated(ex: LegalDocumentVersionOutdatedException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Legal document version outdated")
        problem.setProperty("code", "LEGAL_VERSION_OUTDATED")
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [SirenAlreadyRegisteredException] with a `code: SIREN_ALREADY_REGISTERED` property
     * (HTTP 409), so the sign-up screen does not report a duplicate SIREN as a duplicate email.
     */
    @ExceptionHandler(SirenAlreadyRegisteredException::class)
    fun handleSirenAlreadyRegistered(ex: SirenAlreadyRegisteredException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "SIREN already registered")
        problem.setProperty("code", "SIREN_ALREADY_REGISTERED")
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /** Handles [RnaAlreadyRegisteredException] with a `code: RNA_ALREADY_REGISTERED` property (HTTP 409). */
    @ExceptionHandler(RnaAlreadyRegisteredException::class)
    fun handleRnaAlreadyRegistered(ex: RnaAlreadyRegisteredException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "RNA already registered")
        problem.setProperty("code", "RNA_ALREADY_REGISTERED")
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [HelloAssoFundsConflictException] (transfer receipt confirmation, curator release) with its `code`
     * property (HTTP 409). More specific than [handleConflict], which it takes precedence over.
     */
    @ExceptionHandler(HelloAssoFundsConflictException::class)
    fun handleHelloAssoFundsConflict(ex: HelloAssoFundsConflictException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Conflict")
        problem.setProperty("code", ex.code)
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [FundsNotAvailableException] with a `code: FUNDS_NOT_AVAILABLE` property and the amount still
     * disbursable (HTTP 409). More specific than [handleConflict], which it takes precedence over.
     */
    @ExceptionHandler(FundsNotAvailableException::class)
    fun handleFundsNotAvailable(ex: FundsNotAvailableException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Funds not available")
        problem.setProperty("code", "FUNDS_NOT_AVAILABLE")
        problem.setProperty("disbursable", ex.disbursable)
        problem.setProperty("inTransit", ex.inTransit)
        problem.setProperty("atProvider", ex.atProvider)
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [CollectionCapExceededException] with a `code: COLLECTION_CAP_EXCEEDED` property and
     * the still-acceptable amount (HTTP 409).
     *
     * A plain [ConflictException] would be indistinguishable from "this association cannot collect
     * yet", which the widget already renders on 409 — and the two call for opposite donor actions:
     * come back later versus lower the amount.
     */
    @ExceptionHandler(CollectionCapExceededException::class)
    fun handleCollectionCapExceeded(ex: CollectionCapExceededException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Collection cap reached")
        problem.setProperty("code", "COLLECTION_CAP_EXCEEDED")
        problem.setProperty("remainingCapacity", ex.remainingCapacity)
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [HelloAssoLinkException] with its `code` property, so the dashboard tells invalid keys, an unresolved
     * organization and a missing server configuration apart. Its message never carries a secret.
     */
    @ExceptionHandler(HelloAssoLinkException::class)
    fun handleHelloAssoLink(ex: HelloAssoLinkException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(ex.status, ex.message ?: ex.code)
        problem.setProperty("code", ex.code)
        return ResponseEntity.status(ex.status).body(problem)
    }

    /**
     * Handles [CollectionUnavailableException] with a `code: COLLECTION_UNAVAILABLE` property (HTTP 409), so the
     * widget shows "temporarily unavailable" rather than a generic failure.
     */
    @ExceptionHandler(CollectionUnavailableException::class)
    fun handleCollectionUnavailable(ex: CollectionUnavailableException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Collection unavailable")
        problem.setProperty("code", "COLLECTION_UNAVAILABLE")
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem)
    }

    /**
     * Handles [RateLimitException] (HTTP 429).
     *
     * Includes a `Retry-After` header — [RateLimitException.retryAfterSeconds], matching whatever
     * window the throwing [org.commonlink.security.AuthRateLimiter.check] call was configured
     * with, not a value hardcoded here.
     *
     * Alerted **on burst only**, for the same reason as [handleAccessDenied]: the limiter doing its
     * job on one impatient user is not news, whereas a sustained stream of 429s on the login path
     * is credential stuffing and on the widget path is scripted abuse.
     */
    @ExceptionHandler(RateLimitException::class)
    fun handleRateLimit(ex: RateLimitException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.warn("Rate limit exceeded on {}: {}", path(request), ex.message)
        burst(TechnicalAlertKind.RATE_LIMIT_BURST, request)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.message ?: "Rate limit exceeded")
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .header("Retry-After", ex.retryAfterSeconds.toString())
            .body(problem)
    }

    /**
     * Handles [AccessDeniedException] thrown by `@PreAuthorize` method security (HTTP 403).
     *
     * In Spring Security 7, `AuthorizationDeniedException` (a subclass) is thrown from AOP
     * interceptors inside the MVC dispatch — after `ExceptionTranslationFilter` has already run.
     * Without this handler it would reach [handleGeneric] and produce a 500.
     *
     * Alerted **on burst only**. A single 403 is a user on the wrong screen, or a stale tab after a
     * role change. A sustained stream of them is somebody enumerating endpoints against a token
     * they hold — the shape of the privilege-escalation attempt the 2026-08-20 audit closed (C1),
     * which is exactly the thing worth learning about while it is still happening.
     */
    @ExceptionHandler(AccessDeniedException::class)
    fun handleAccessDenied(ex: AccessDeniedException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.warn("Access denied on {}: {}", path(request), ex.message)
        burst(TechnicalAlertKind.ACCESS_DENIED_BURST, request)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Access denied")
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(problem)
    }

    /**
     * Handles [NotFoundException] for any resource not found (HTTP 404).
     */
    @ExceptionHandler(NotFoundException::class)
    fun handleNotFound(ex: NotFoundException): ResponseEntity<ProblemDetail> {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.message ?: "Not found")
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem)
    }

    /**
     * Handles [BadGatewayException] when an upstream dependency is unavailable (HTTP 502).
     *
     * Alerted: the throw sites are the INSEE registry lookup and the VOP payee check, so this
     * status means association onboarding and IBAN verification are both stalled — a state no user
     * can resolve and no user will report as anything but "the site is broken".
     */
    /**
     * Handles [BridgeRequestRefusedException] — Bridge answered the initiation and refused it.
     *
     * Logged at ERROR and **never alerted**, unlike every other [BadGatewayException]. Bridge is
     * not unavailable here: it understood the request and said no, so nothing about it is an
     * incident an operator can act on at night. Three alert e-mails went out on 2026-09-23 because
     * a tab character had been pasted into a payout's label, and noise of that kind is exactly what
     * makes a real outage go unnoticed.
     *
     * The status stays 502 rather than becoming a 4xx: from the caller's side the transfer still
     * could not be initiated, and the frontend already treats that as one failure to report.
     */
    @ExceptionHandler(BridgeRequestRefusedException::class)
    fun handleBridgeRefusal(ex: BridgeRequestRefusedException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.error("Bridge refused the request on {}: {}", path(request), ex.message)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.message ?: "Bad gateway")
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(problem)
    }

    /**
     * Handles [HelloAssoCheckoutRefusedException] — HelloAsso answered the checkout creation and refused it.
     *
     * Logged at ERROR and **never alerted**, for the same reason as [handleBridgeRefusal]: HelloAsso is up, the
     * request we built is what needs fixing. The status stays 502, which the donation page already reports.
     */
    @ExceptionHandler(HelloAssoCheckoutRefusedException::class)
    fun handleHelloAssoCheckoutRefusal(
        ex: HelloAssoCheckoutRefusedException,
        request: HttpServletRequest?,
    ): ResponseEntity<ProblemDetail> {
        appLogger.error("HelloAsso refused the checkout on {}: {}", path(request), ex.message)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.message ?: "Bad gateway")
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(problem)
    }

    @ExceptionHandler(BadGatewayException::class)
    fun handleBadGateway(ex: BadGatewayException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.error("Upstream dependency unavailable on {}: {}", path(request), ex.message)
        alert(TechnicalAlertKind.UPSTREAM_UNAVAILABLE, request, ex)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.message ?: "Bad gateway")
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(problem)
    }

    /**
     * Handles [UnprocessableEntityException], e.g. when VOP is attempted on an IBAN with invalid status (HTTP 422).
     *
     * Logged at DEBUG and never alerted. Every throw site is a business rule refusing a user
     * action — campaign state transitions, file size and MIME checks, publication guards — so this
     * is expected traffic. Its messages also interpolate user-supplied values, which is a second
     * reason to keep them out of an e-mail channel.
     */
    @ExceptionHandler(UnprocessableEntityException::class)
    fun handleUnprocessableEntity(ex: UnprocessableEntityException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.debug("Unprocessable entity on {}: {}", path(request), loggable(ex.message))
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.message ?: "Unprocessable entity")
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(problem)
    }

    /**
     * Handles every [CodedAppException] (e.g. [ExportProfileInvalidException], [AccountingExportException]) with its
     * status and its `code` property, so the screen shows the message of the rule that failed.
     *
     * Never alerted. A 4xx is a user mistake, logged at DEBUG like [handleUnprocessableEntity]. Every code today is a
     * 4xx; a 5xx code (a deliberate, known server-side refusal) would be logged at WARN so it stays visible without
     * paging anyone.
     */
    @ExceptionHandler(CodedAppException::class)
    fun handleCoded(ex: CodedAppException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        if (ex.httpStatus.is5xxServerError) {
            appLogger.warn("Refused with {} on {}: {}", ex.httpStatus.value(), path(request), ex.errorCode)
        } else {
            appLogger.debug("Refused with {} on {}: {}", ex.httpStatus.value(), path(request), ex.errorCode)
        }
        val problem = ProblemDetail.forStatusAndDetail(ex.httpStatus, ex.message ?: ex.errorCode)
        problem.setProperty("code", ex.errorCode)
        return ResponseEntity.status(ex.httpStatus).body(problem)
    }

    /**
     * Handles [MolliePaymentException] when the Mollie payment gateway is unreachable or returns an error (HTTP 502).
     *
     * Alerted: this is the donation path failing. Every occurrence is a donor who tried to give and
     * could not, and the association hears about it before anybody on the team otherwise would.
     */
    @ExceptionHandler(MolliePaymentException::class)
    fun handleMolliePayment(ex: MolliePaymentException, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.error("Mollie payment error on {}: {}", path(request), ex.message)
        alert(TechnicalAlertKind.PAYMENT_GATEWAY_FAILURE, request, ex)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Payment gateway error")
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(problem)
    }

    /**
     * Catch-all handler for any unhandled [Exception] (HTTP 500).
     *
     * Logs the full stack trace at ERROR level but returns only a generic message to the
     * client to avoid leaking internal implementation details.
     *
     * Alerted: reaching here means an exception nobody anticipated escaped a controller, which is
     * by definition a defect. [TechnicalAlertService] filters out client disconnects, the one
     * routine visitor to this handler.
     */
    @ExceptionHandler(Exception::class)
    fun handleGeneric(ex: Exception, request: HttpServletRequest?): ResponseEntity<ProblemDetail> {
        appLogger.error("Unexpected error on {}", path(request), ex)
        alert(TechnicalAlertKind.UNHANDLED_EXCEPTION, request, ex)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred")
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(problem)
    }

    /**
     * Reports a failure worth an e-mail on first occurrence.
     *
     * Wrapped in a try/catch even though [TechnicalAlertService] already swallows its own errors:
     * the provider lookup happens here, and an exception escaping an exception handler replaces a
     * handled failure with an unhandled one — the single worst outcome available at this point.
     */
    private fun alert(kind: TechnicalAlertKind, request: HttpServletRequest?, ex: Throwable) {
        try {
            technicalAlertServiceProvider.ifAvailable?.reportFailure(kind, request?.method, path(request), ex)
        } catch (e: Exception) {
            appLogger.warn("Technical alert {} could not be raised: {}", kind, e.javaClass.simpleName)
        }
    }

    /** Records one occurrence of a rate-based signal. See [alert] for the try/catch rationale. */
    private fun burst(kind: TechnicalAlertKind, request: HttpServletRequest?) {
        try {
            technicalAlertServiceProvider.ifAvailable?.reportBurst(kind, request?.method, path(request))
        } catch (e: Exception) {
            appLogger.warn("Burst alert {} could not be raised: {}", kind, e.javaClass.simpleName)
        }
    }

    /**
     * Request path **without** the query string.
     *
     * Query strings carry verification tokens and e-mail addresses on this API, and these values
     * end up in logs and in alert e-mails — neither of which is an access-controlled channel.
     */
    private fun path(request: HttpServletRequest?): String = request?.requestURI ?: "(unknown)"

    companion object {
        /**
         * [message] made safe for a single log line: every control character (CR, LF, TAB, NEL…) and the Unicode
         * line / paragraph separators are written as a visible escape (`\n`, `\u2028`…), so a user-supplied value
         * embedded in an exception message can neither start a forged log line nor hide text. Null stays null.
         */
        internal fun loggable(message: String?): String? {
            if (message == null || message.none(::mustEscape)) return message
            return buildString(message.length + 8) {
                for (c in message) {
                    when {
                        c == '\r' -> append("\\r")
                        c == '\n' -> append("\\n")
                        c == '\t' -> append("\\t")
                        mustEscape(c) -> append("\\u").append("%04x".format(c.code))
                        else -> append(c)
                    }
                }
            }
        }

        /** Whether [c] must not reach a log line as-is: a control character or a Unicode line / paragraph separator. */
        private fun mustEscape(c: Char): Boolean = Character.isISOControl(c) || c == '\u2028' || c == '\u2029'
    }
}
