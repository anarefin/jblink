# Blnk test parity (10 §4)

Ported Blnk Go tests and the JUnit classes that cover their scenarios. "Not applicable" marks a
scenario whose mechanism the Java design removes on purpose.

## `api/errors_test.go` (ticket 02)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRespondCodeDualPayload` | `ErrorEnvelopeTest.respondCodeDualPayload` | Ported |
| `TestRespondCodeLegacyKeyAndValue` | `ErrorEnvelopeTest.respondCodeLegacyKeyAndValue`, `LedgerExceptionHandlerTest.transactionValidationUsesTheLegacyErrorsKey` | Ported |
| `TestRespondErrorTypedAPIError` | `LedgerExceptionHandlerTest.everyCatalogueCodeIsAnsweredWithItsStatusAndTheStandardEnvelope`, `ErrorCodeTest.legacyCodesAreAcceptedOnlyAsAliases` | Ported |
| `TestRespondErrorUpgrade` | Not applicable: services throw the entity-specific code directly (06 §2) | — |
| `TestRespondErrorSentinels` | `LedgerExceptionHandlerTest.everyCatalogueCodeIsAnsweredWithItsStatusAndTheStandardEnvelope`, `resourceLockedAnswers423WithRetryAfter` | Ported (typed exceptions replace sentinels) |
| `TestRespondErrorMessagePatterns` | Not applicable: message-substring classification is removed (D-3); `LedgerExceptionTest.theCodeComesFromTheExceptionNotItsMessage` asserts the opposite | — |
| `TestClassifyMessageMixedRefundBatchError` | Not applicable (D-3); the refund batch ticket raises `GEN_CONFLICT` explicitly | — |
| `TestRespondErrorFallbackSanitizes` | `LedgerExceptionHandlerTest.unexpectedExceptionIsSanitisedAndLoggedWithTheRequestId`, `genInternalNeverEchoesTheExceptionMessage`, `LedgerErrorControllerTest.anUnexpectedFilterFailureIsSanitised` | Ported |
| `TestRespondErrorWithDefault` | `LedgerExceptionHandlerTest.otherServerCodesKeepTheirMessage` | Ported |
| `TestRespondBareAPIErrorShape` | `ErrorEnvelopeTest.respondBareApiErrorShape` | Ported; the top-level `code` is canonical, since legacy codes are never emitted (06 §2) |
| `TestRespondNestedAPIErrorShape` | `ErrorEnvelopeTest.respondNestedApiErrorShape` | Ported; same note |

## `api/error_detail_api_test.go` (ticket 02, partly)

| Go scenario | Java test | Status |
|---|---|---|
| `malformed transaction body` | `LedgerExceptionHandlerTest.malformedBodyIsGenMalformedRequest` | Ported |
| `transaction not found`, `ledger not found`, `balance not found`, `identity not found`, `reconciliation not found`, `bulk void empty list`, `invalid inflight action`, `invalid balance timestamp` | The code mapping is covered by `everyCatalogueCodeIsAnsweredWithItsStatusAndTheStandardEnvelope`; the endpoint cases move to the tickets that add those endpoints | Pending (endpoint tickets) |

## `api/middleware/request_size_test.go` (ticket 02)

| Go scenario | Java test | Status |
|---|---|---|
| `body within the limit is read normally` | `HttpHardeningTest.bodyWithinTheLimitIsReadNormally`, `RequestSizeLimitFilterTest.aChunkedBodyWithinTheLimitIsReadNormally` | Ported |
| `body over the limit cannot be fully read` | `HttpHardeningTest.bodyOverTheLimitIsRejectedBeforeTheController`, `RequestSizeLimitFilterTest.aChunkedBodyOverTheLimitCannotBeFullyRead`, `HttpHardeningIT.anOversizedBodyIsRefusedWith413BeforeAuthentication` | Ported |
| `multipart uploads are not capped by this middleware` | `HttpHardeningTest.multipartUploadsAreNotCappedByThisFilter` | Ported |
| `non-positive limit disables the cap` | `RequestSizeLimitFilterTest.aNonPositiveLimitDisablesTheCap` | Ported |

## `api/middleware/auth.go`, master-key branch (ticket 03)

Blnk's single global master key becomes a per-tenant `mk_<tenant_id>_<secret>` (D-8, A-14), so these
are new Java tests, not one-to-one ports. The API-key scenarios of `auth_test.go` belong to ticket 04.

| Scenario | Java test | Status |
|---|---|---|
| Missing key is 401 | `TenantAdminAndAuthIT.badCredentialsGetBlnkStyleAuthErrors` | New (`AUTH_MISSING_API_KEY`) |
| Wrong master key is 401 | `TenantAdminAndAuthIT.badCredentialsGetBlnkStyleAuthErrors`, `TenantServiceIT.masterKeyAuthenticationRefusesBadKeysAndSuspendedTenants` | New (`AUTH_INVALID_API_KEY`) |
| `BLNK_SERVER_SECURE=false` skips auth | `SecureModeTest`, `InsecureLocalModeIT` | Ported, restricted to profile `local` (07 §4.1) |
| Tenant isolation (RLS) | `TenantIsolationIT` | New (07 §2, 10 §4) |

## `api/middleware/metrics_security_test.go` (ticket 05)

| Go scenario | Java test | Status |
|---|---|---|
| `TestMetricsAuth_TokenMatrix` (all 19 rows, same names) | `MetricsBearerTokenFilterTest.tokenMatrix`; over HTTP `ObservabilityIT.metricsWithoutATokenIs401TokenRequired`, `metricsWithAWrongTokenIs401InvalidBearerToken`, `theRightTokenScrapesHttpJvmAndHikariMetrics`, `MetricsLockdownIT` | Ported. "Secure off" means `secure=false` under profile `local` (07 §4.1) |
| `TestMetricsAuth_TokenInQueryStringIsNotAccepted` | `MetricsBearerTokenFilterTest.tokenInQueryStringIsNotAccepted`, `ObservabilityIT.aTokenInTheQueryStringIsNotAccepted` | Ported |
| `TestMetricsAuthHandler_TokenMatrix` | Covered by `tokenMatrix`: the worker's monitoring port serves the same Actuator endpoint behind the same filter chain | Ported |
| `TestMetricsAuthHandler_LockdownResponseIsJSON` | `MetricsBearerTokenFilterTest.lockdownResponseIsTheBlnkJsonEnvelope` | Ported (the envelope adds `details: null`, 06 §1) |
| `TestSecurityHeaders_*`, `TestRateLimitMiddleware_*` | Security headers: ticket 02 (`HttpHardeningTest`); rate limits: their own ticket | — |

## `api/api_logging_test.go` (ticket 05)

| Go scenario | Java test | Status |
|---|---|---|
| `TestLogrusAccessLoggerDropsQueryString` | `ObservabilityIT.aRequestsLogLinesCarryItsRequestIdTenantPrincipalAndTraceIds` | Ported, plus the 09 §2 MDC keys (`request_id`, `tenant_id`, `principal`, `trace_id`, `span_id`) |
| (new) no credential in logs | `ObservabilityIT.noCredentialEverReachesTheLogs` | New (09 §2, 10 §4) |
