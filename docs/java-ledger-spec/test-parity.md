# Jblink test parity (10 §4)

Ported Jblink Go tests and the JUnit classes that cover their scenarios. "Not applicable" marks a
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

Jblink's single global master key becomes a per-tenant `mk_<tenant_id>_<secret>` (D-8, A-14), so these
are new Java tests, not one-to-one ports. The API-key scenarios of `auth_test.go` belong to ticket 04.

| Scenario | Java test | Status |
|---|---|---|
| Missing key is 401 | `TenantAdminAndAuthIT.badCredentialsGetJblinkStyleAuthErrors` | New (`AUTH_MISSING_API_KEY`) |
| Wrong master key is 401 | `TenantAdminAndAuthIT.badCredentialsGetJblinkStyleAuthErrors`, `TenantServiceIT.masterKeyAuthenticationRefusesBadKeysAndSuspendedTenants` | New (`AUTH_INVALID_API_KEY`) |
| `JBLINK_SERVER_SECURE=false` skips auth | `SecureModeTest`, `InsecureLocalModeIT` | Ported, restricted to profile `local` (07 §4.1) |
| Tenant isolation (RLS) | `TenantIsolationIT` | New (07 §2, 10 §4) |

## `api/middleware/auth_test.go`, API-key branch, and `scope.go` (ticket 04)

| Go scenario | Java test | Status |
|---|---|---|
| `TestGetResourceFromPath` (all cases) | `ScopeMatrixTest.mapsThePathToItsResource`, `unknownSegmentsMapToNoResource` | Ported; adds `balances-snapshots` (07 §5) |
| `TestAuthMiddleware_ReadScopedKeysCanPOSTQueryRoutes` | `ScopeMatrixTest.readScopedKeysCanPostQueryRoutes`, `ScopeMatrixApiTest.readOnlyPostQueriesNeedOnlyRead` | Ported |
| `Valid API key with read permission`, `Insufficient permissions`, `Comprehensive key for …` | `ScopeMatrixApiTest.eachResourceAndActionNeedsItsOwnScope` (every resource × method) | Ported |
| `Comprehensive key for POST /hooks` | `ScopeMatrixApiTest.hooksNeedTheMasterKeyOrAHooksWildcardScope` | Changed: hooks need the master key or `hooks:*` (07 §5), so per-action hook scopes get `AUTH_MASTER_KEY_REQUIRED` |
| `Comprehensive key for POST /refund-transaction` | `ScopeMatrixApiTest.specialSegmentsMapToTheirResource` | Ported |
| `Unknown resource type` | `ScopeMatrixApiTest.anUnknownResourceIsRefused`, `ApiKeysIT.badKeysGetJblinkStyleAuthErrors` | Ported |
| `metadata:write scoped key allows POST /:id/metadata` and the wildcard variants | `ScopeMatrixTest.metadataWritersMayPostEntityMetadata`, `ScopeMatrixApiTest.specialSegmentsMapToTheirResource` | Ported |
| `scoped key without metadata:write gets insufficient permissions not unknown resource` | `ScopeMatrixTest.scopedKeyWithoutMetadataWriteGetsInsufficientPermissionsNotUnknownResource` | Ported |
| `Invalid API key`, `Expired API key`, `Revoked API key`, `Missing API key` | `ScopeMatrixApiTest.invalidAndExpiredKeysAreUnauthorized`, `ApiKeysIT.badKeysGetJblinkStyleAuthErrors`, `ApiKeysIT.aRevokedKeyStopsWorkingImmediately` | Ported; a revoked key is `AUTH_INVALID_API_KEY` (ticket 04), not Jblink's expired code |
| `Valid master key`, `Near-miss master key is rejected` | `TenantAdminAndAuthIT` (ticket 03) | Per-tenant master key (A-14) |
| `TestInjectAPIKeyToMetadata` | `ScopeMatrixApiTest.postBodiesFromAnApiKeyAreStampedWithTheKeyId`, `aMissingOrNonObjectMetaDataIsReplaced`, `masterKeyBodiesAndNonJsonBodiesAreLeftAlone` | Ported (API-11); the JWT `sub` variant is in the ticket 12 section |
| `HasPermission`, `ScopeCovers`, `CanGrantScopes` | `ScopesTest` | Ported |

## `api/apikeys_test.go`, `api/apikeys_http_test.go` (ticket 04)

| Go scenario | Java test | Status |
|---|---|---|
| `TestResolveAPIKeyOwner` (all cases) | `ApiKeyServiceIT.theMasterKeyMustNameAnOwner`, `anApiKeyManagesItsOwnOwnerByDefault`, `anApiKeyCannotManageAnotherOwner` | Ported |
| `API key principal is required` | `ApiKeyController.required` (401 `AUTH_MISSING_PRINCIPAL`) | Ported |
| `TestValidateGrantedScopes` (all cases) | `ScopesTest`, `ApiKeyServiceIT.anApiKeyCannotGrantScopesBroaderThanItsOwn`, `theMasterKeyCanGrantAnyValidScopeButNotUnknownOnes` | Ported; unknown scopes from the master key are 400 `APIKEY_INVALID` |
| `TestCreateAPIKeyHTTP` | `ApiKeysIT.theMasterKeyCreatesAKeyAndSeesItsPlaintextOnlyOnce`, `missingRequiredFieldsAre400`, `anApiKeyCannotGrantBroaderScopes`, `anApiKeyCannotManageAnotherOwnersKeys` | Ported |
| `TestListAPIKeysHTTP` | `ApiKeysIT.theMasterKeyCreatesAKeyAndSeesItsPlaintextOnlyOnce`, `theMasterKeyMustNameAnOwner`, `anApiKeyAuthenticatesBindsItsTenantAndManagesItsOwnOwner`, `anApiKeyCannotManageAnotherOwnersKeys` | Ported |
| `TestRevokeAPIKeyHTTP` | `ApiKeysIT.aRevokedKeyStopsWorkingImmediately`, `anUnknownKeyIdIs404`, `anApiKeyCannotManageAnotherOwnersKeys` | Ported; another owner's key is 403 `AUTH_CROSS_OWNER_ACCESS` |

## `database/api_key_test.go` (ticket 04)

| Go scenario | Java test | Status |
|---|---|---|
| `TestCreateAPIKey_Success` | `ApiKeyServiceIT.createReturnsThePlaintextOnceAndStoresOnlyItsPrefixAndBcryptHash` | Ported |
| `TestGetAPIKey_Success` | `ApiKeyServiceIT.verifyFindsTheKeyAndItsTenantBeforeTheTenantIsKnown`, `ApiKeyIsolationIT.theDefinerLookupFindsKeysBeforeTheTenantIsKnown` | Ported (SECURITY DEFINER lookup) |
| `TestGetAPIKey_NotFound` | `ApiKeyServiceIT.unknownOrWrongKeysAreInvalid` | Ported |
| `TestRevokeAPIKey_Success`, `TestRevokeAPIKey_NotFound` | `ApiKeyServiceIT.revokeMarksTheKeyAndAnnouncesItsPrefix` | Ported |
| `TestUpdateLastUsed_Success` | `ApiKeyServiceIT.recordUseStampsLastUsedAt`, `ApiKeysIT.theCacheHoldsNoSecretAndUseIsRecorded`, `ScopeMatrixApiTest.lastUsedIsRecordedAtMostOncePerMinute` | Ported |
| `TestListAPIKeys_Success`, `TestListAPIKeys_EmptyResult` | `ApiKeyServiceIT.listReturnsTheOwnersKeysNewestFirst` | Ported |
| `*_DatabaseError`, `TestListAPIKeys_ScanError` | Not applicable: sqlmock driver failures; real PostgreSQL is used | — |
| Tenant isolation (RLS) | `ApiKeyIsolationIT` | New (10 §6) |

## `api/middleware/metrics_security_test.go` (ticket 05)

| Go scenario | Java test | Status |
|---|---|---|
| `TestMetricsAuth_TokenMatrix` (all 19 rows, same names) | `MetricsBearerTokenFilterTest.tokenMatrix`; over HTTP `ObservabilityIT.metricsWithoutATokenIs401TokenRequired`, `metricsWithAWrongTokenIs401InvalidBearerToken`, `theRightTokenScrapesHttpJvmAndHikariMetrics`, `MetricsLockdownIT` | Ported. "Secure off" means `secure=false` under profile `local` (07 §4.1) |
| `TestMetricsAuth_TokenInQueryStringIsNotAccepted` | `MetricsBearerTokenFilterTest.tokenInQueryStringIsNotAccepted`, `ObservabilityIT.aTokenInTheQueryStringIsNotAccepted` | Ported |
| `TestMetricsAuthHandler_TokenMatrix` | Covered by `tokenMatrix`: the worker's monitoring port serves the same Actuator endpoint behind the same filter chain | Ported |
| `TestMetricsAuthHandler_LockdownResponseIsJSON` | `MetricsBearerTokenFilterTest.lockdownResponseIsTheJblinkJsonEnvelope` | Ported (the envelope adds `details: null`, 06 §1) |
| `TestSecurityHeaders_*`, `TestRateLimitMiddleware_*` | Security headers: ticket 02 (`HttpHardeningTest`); rate limits: see the ticket 12 section below | — |

## `api/api_logging_test.go` (ticket 05)

| Go scenario | Java test | Status |
|---|---|---|
| `TestLogrusAccessLoggerDropsQueryString` | `ObservabilityIT.aRequestsLogLinesCarryItsRequestIdTenantPrincipalAndTraceIds` | Ported, plus the 09 §2 MDC keys (`request_id`, `tenant_id`, `principal`, `trace_id`, `span_id`) |
| (new) no credential in logs | `ObservabilityIT.noCredentialEverReachesTheLogs` | New (09 §2, 10 §4) |

## `api/middleware/auth_test.go`, rate limit and JWT (ticket 12)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRateLimitMiddleware`: "Rate limiting disabled when config is nil" | `RateLimitTest.unsetMeansJblinksEffectivelyUnlimitedDefault` | Ported: no limit configured means no bucket is consulted |
| `TestRateLimitMiddleware`: "Rate limiting enabled" (rps 100, burst 10) | `RateLimitTest.bothSetAreTakenAsTheyAre`, `RateLimitIT.aCredentialsBurstIsSharedByBothInstancesThen429WithRetryAfter` | Ported; buckets are per tenant and credential in Redis, shared by two app instances |
| (new) rps/burst defaults, tenant overrides, isolation, IP fallback | `RateLimitTest`, `RateLimitIT.oneTenantOrKeyNeverConsumesAnothersCapacity`, `bearerCallersAreLimitedPerSubject`, `aTenantsOwnSettingsOverrideTheGlobalLimit`, `unauthenticatedRequestsAreLimitedByClientIpButHealthProbesNever`, `bucketsAreStoredUnderTheTenantsRedisPrefix` | New (07 §3, §6; 09 §1) |
| `TestInjectAPIKeyToMetadata` (JWT variant) | `JwtAuthIT.postBodiesFromAJwtAreStampedWithItsSubject`, `existingMetaDataKeepsItsKeysAndGainsTheStamp`, `masterKeyBodiesAreNotStamped` | Ported (API-11) |
| (new) JWT auth matrix | `JwtAuthIT` (valid, nested tenant claim, expired / wrong issuer / wrong key / malformed, no `exp`, wrong or missing audience, missing or unknown tenant, suspended tenant, equal-scope parity with API keys, `tenant_admin`, `platform_admin`, public paths), `LedgerJwtDecodersTest` | New (07 §1, §4.2) |

## `api/ledger_api_test.go`, `ledger_test.go`, `database/ledger_test.go` (ticket 06)

| Go scenario | Java test | Status |
|---|---|---|
| `TestCreateLedger` (Valid Ledger), `ledger_test TestCreateLedger`, `TestCreateLedger_Success` | `LedgersIT.createLedgerReturns201WithAServerIdAndUtcTimestamp` | Ported |
| `TestCreateLedger` (Empty Name) | `LedgersIT.aMissingOrBlankNameIs400WithTheLegacyErrorsKey` | Ported |
| `TestGetLedger`, `TestGetLedgerByID`, `TestGetLedgerByID_Success` | `LedgersIT.createLedgerReturns201WithAServerIdAndUtcTimestamp` | Ported |
| `TestGetLedgerByID_NotFound` | `LedgersIT.anUnknownLedgerIs404` | Ported |
| `TestGetAllLedgers` (Default pagination), `TestGetAllLedgers_Success`, `TestGetAllLedgers_Empty` | `LedgersIT.listPagesWithLimitDefaultTenAndOffsetNewestFirst` | Ported (a tenant always has its general ledger, so a list is never empty) |
| `TestGetAllLedgers` (Invalid limit / offset), `TestGetAllLedgers_InvalidLimit` | `LedgersIT.listRefusesBadPagination` | Ported |
| `TestGetAllLedgers` (Query param filter) | `LedgersIT.listAppliesQueryFilters` | Ported |
| `TestGetAllLedgers` (Malformed filter operator) | `LedgersIT.listRefusesMalformedFiltersListingEveryProblem` | Ported |
| `TestUpdateLedger` (Valid update), `ledger_test TestUpdateLedger`, `TestUpdateLedger_Success` | `LedgersIT.putChangesOnlyTheName` | Ported |
| `TestUpdateLedger` (Invalid JSON / Empty name / Nonexistent), `TestUpdateLedgerNotFound`, `TestUpdateLedger_NotFound` | `LedgersIT.putRefusesBadBodiesAndUnknownLedgers` | Ported |
| `TestFilterLedgers` (Filter by name eq / Include count) | `LedgersIT.filterReturnsABareArrayOrDataWithTotalCount` | Ported |
| `TestFilterLedgers` (Malformed JSON / Invalid logical operator / Invalid filter operator / Oversized limit / Negative limit) | `LedgersIT.filterRefusesBadRequests` | Ported |
| `TestFilterLedgers` (Zero limit uses default page size) | `LedgersIT.aZeroLimitUsesTheDefaultPageSizeOfTwenty` | Ported |
| `TestCreateLedger_UniqueViolation`, `TestUpdateLedger_UniqueViolation` | Not applicable: ids are server-generated UUIDv7 and names are not unique | — |
| `*_QueryError` | Not applicable: sqlmock driver failures; real PostgreSQL is used | — |
| (new) general ledger per tenant | `LedgersIT.theGeneralLedgerIsPresentedAndAddressedAsGeneralLedgerIdPerTenant`, `GeneralLedgerIdsTest` | New (02 §2.2, ID-3) |
| (new) scopes | `LedgersIT.aReadKeyMayFilterAndListButNotCreate` | New (07 §5) |
| (new) SQL injection | `LedgersIT.hostileFieldsAndKeysAreRefusedAndHostileValuesMatchLiterally`, `FilterCompilerTest.aHostileFieldNameIsRefusedAndNeverReachesTheSql`, `aHostileValueOnlyEverTravelsAsABoundParameter`, `rejectsMetaDataWithInvalidKeyFormat` | New (10 §4) |
| Tenant isolation (RLS) | `TenantIsolationIT` (ticket 03; ticket 06 adds no table) | Covered |

## `internal/filter/filter_test.go`, `api/filter_helper_test.go` (ticket 06)

| Go scenario | Java test | Status |
|---|---|---|
| `TestResolveOperator`, `TestResolveLogicalOperator`, `TestIsValidOperator` | `FilterRequestsTest.resolveOperator`, `resolveOperatorRejectsUnknownNames`, `resolveLogicalOperator` | Ported |
| `TestParseFromQuery` (all 12 cases) | `FilterRequestsTest` (same names, camel-cased) | Ported. An unknown operator suffix is refused rather than skipped (05 §13.1) |
| `TestQueryOptionsDefaultSortOrder` | `FilterRequestsTest.bodySortOrderDefaultsToDescAndSortByIsNormalised` | Ported |
| `TestParseFiltersFromBodyLogicalOperator`, `TestHasFiltersTreatsParseErrorsAsFilters` | `FilterRequestsTest.bodyAcceptsOrAndDefaultsToAnd`, `bodyRejectsInvalidLogicalOperator`, `returnsErrorForInvalidLogicalOperator` | Ported |
| `TestValidate` (all cases) | `FilterCompilerTest.rejectsUnknownFields`, `rejectsMetaDataWithInvalidKeyFormat`, `malformedOperandsAreRefusedRatherThanDropped`; logical/operator cases in `FilterRequestsTest` | Ported ("unsupported table" is impossible: schemas are typed constants) |
| `TestBuild`, `TestBuildWithOptions`, `TestBuildConditionExpression`, `TestBuildOrderBy` | `FilterCompilerTest` (`buildsEqualityCondition`, `joinsWithAndByDefault`, `joinsWithOrAndWrapsConditions`, `buildsInWithOneCollectionParameter`, `buildsBetweenConditionWithNumericOperands`, `buildsNullChecksWithoutParameters`, `sortsByAnyWhitelistedColumn`) | Ported |
| `TestValidateSortField`, `TestValidateSortByForTable` | `FilterCompilerTest.rejectsSortFieldsOutsideTheWhitelist` | Ported. An invalid `sort_by` is refused with 400 rather than coerced to the default |
| `TestGetValidFieldsForTable` (ledgers) | `FilterCompilerTest.theLedgerWhitelistIsExactlyThatOf05Section13` | Ported; the other entities register their lists with their tickets |
| `TestBuildBalanceIdCondition` | `FilterCompilerTest.aVirtualFieldMatchesAnyOfItsColumns`, `aVirtualFieldRefusesOperatorsItDoesNotImplement` (on a transactions schema registered in the test) | Ported |
| `TestBuildIndicatorCondition` | Ticket 11 (transactions) | Pending |

## `api/balance_api_test.go`, `balance_test.go`, `database/balance_test.go` (ticket 07)

| Go scenario | Java test | Status |
|---|---|---|
| `TestCreateBalance` (Valid Balance), `balance_test TestCreateBalance`, `TestCreateBalance_Success` | `BalancesIT.createReturns201WithAnEmptyVersionOneBalance`, `BalanceSchemaIT.aNewBalanceStartsEmptyAtVersionOneAndKeepsExactAmounts` | Ported |
| `TestCreateBalance` (Missing Ledger ID / Missing Currency) | `BalancesIT.aMissingLedgerOrCurrencyIs400WithTheLegacyErrorsKey` | Ported; the code is `BAL_VALIDATION_ERROR` (ticket 07) |
| `CreateBalance` foreign_key_violation ("Invalid ledger ID") | `BalancesIT.anUnknownLedgerIsRejectedAsJblinkDoes`, `BalanceSchemaIT.aBalanceMustReferenceAnExistingLedger` | Ported; another tenant's ledger is unknown too |
| `TestCreateBalance_WithIndicator` (all cases), `TestCreateBalance_DuplicateIndicatorCurrency` | `BalancesIT.indicatorsLiveOnlyInTheGeneralLedgerUniquePerTenantAndCurrency`, `surroundingWhitespaceIsTrimmedFromTheIndicator`, `BalanceSchemaIT.indicatorAndCurrencyAreUniquePerTenant` | Ported; uniqueness is per tenant (D-10) |
| `TestCreateBalance_UniqueViolation` (balance_id) | Not applicable: ids are server-generated UUIDv7 | — |
| `TestGetBalance`, `TestGetBalanceWithIncludes` (ledger), `TestGetBalanceByID`, `TestGetBalanceByID_Success`, `TestGetBalanceByID_NotFound` | `BalancesIT.getReturnsTheBalanceEmbeddingTheLedgerOnRequestOr404` | Ported; `include[]=identity` is ticket 29 |
| `TestGetBalanceByIndicator` (api and balance_test), `TestGetBalanceByIndicator_Success`, `_NotFound` | `BalancesIT.getByIndicatorAndCurrencyFindsTheGeneralLedgerBalance` | Ported |
| `TestGetBalances`, `TestGetAllBalances`, `TestGetAllBalances_Success`, `TestGetAllBalances_Empty` | `BalancesIT.listPagesByTenWithQueryFilters`, `aFreshTenantListsNoBalances` | Ported |
| `TestFilterBalances` (all cases) | `BalancesIT.filterAppliesTheBalanceWhitelistWithNumericAmountComparisons`, `generalLedgerFiltersUseThePublicId` | Ported |
| `TestGetValidFieldsForTable` (balances) | `FilterCompilerTest.theBalanceWhitelistIsExactlyThatOf05Section13WithNumericAmounts` | Ported |
| `TestGetBalanceByID_WithQueuedTransactions*`, `_WithoutQueuedTransactions` | `BalancesIT.withQueuedAddsThePendingQueuedSums` | Ported (ticket 16); only `with_queued=true` adds the fields |
| `database/transactions_test.go` `TestGetQueuedAmounts_Success`, `_NoTransactions` | `QueuedDebitGuardIT.queuedAmountsSumThePendingQueuedRows`, `queuedAmountsAreZeroWithoutQueuedRows` | Ported (ticket 16) against PostgreSQL; queued splits count by their legs |
| `TestGetQueuedAmounts_InvalidAmount` | `QueuedAmountsTest.anInvalidAmountIsAnError` | Ported (ticket 16) |
| `TestGetQueuedAmounts_QueryError` | Not applicable: sqlmock driver failure | — |
| `TestQueuedTransactionHasChild` (exists=true/false) | `QueuedDebitGuardIT.aQueuedParentHasAChildOnceItsCopyIsWritten` | Ported (ticket 16); a child counts once it is terminal (APPLIED, INFLIGHT, REJECTED, VOID) |
| (new) D-14 sync-path guard, worker `enable-queued-checks` (TE-4, TE-5) | `QueuedDebitGuardIT`, `QueuedDebitRuleTest`, `SyncVersusQueuedConcurrencyIT.queuedDebitsAcceptedFirstAreNeverStarvedByConcurrentSyncDebits` | New (10 §4 concurrency row) |
| `TestUpdateBalancesWithTransaction`, `TestUpdateBalance*`, `TestUpdateBalances*` | `TransactionSchemaIT.aBalanceWriteWithAStaleVersionAffectsNoRow`, `TransactionServiceIT.aBalanceChangedUnderItsVersionCheckIsAConflictAndRollsBack` | Ported (ticket 08) |
| `TestGetBalanceByIDLite_*`, `TestGetBalancesByIDsLite_*`, `TestGetSourceDestination_*` | `TransactionServiceIT.anUnknownBalanceIsNotFound`, `anUnknownIndicatorIsCreatedWithTheTransactionsCurrencyAndPrecision`, `TransactionsIT.anotherTenantsBalanceIsNotFound` | Ported (ticket 08); the batch read arrives with the tickets that use it |
| api `TestUpdateBalanceIdentity` (valid update, missing `identity_id`, invalid JSON, unknown identity, unknown balance) | `BalancesIT.putIdentityLinksTheBalanceToAnIdentity`, `putIdentityIsTenantScopedAndNeedsIdentitiesRead` | Ported (26–40 final fix pass). Deviations: a missing or blank `identity_id` is 400 `GEN_VALIDATION_ERROR` (Jblink's Gin binding answers `GEN_MALFORMED_REQUEST`); an API key also needs `identities:read` (security over parity, as item 15) |
| Snapshot, at-time and lineage tests | Tickets 31, 37, 38 (below) | See their sections; `include[]=identity` is not built |
| `TestContains_*`, `TestIsAlreadyExists`, `*_QueryError`, `*_BeginTxError`, `*_CommitError` | Not applicable: Go helpers and sqlmock driver failures | — |
| (new) omitempty rules (API-5) and exact JSON numbers (API-4) | `BalancesIT.theResponseOmitsOnlyJblinksOmitemptyFields`, `amountsAreExactJsonNumbers` | New (10 §4) |
| (new) fixed precision (D-15) | `BalancesIT.aPositiveIntegerPrecisionIsFixedAndZeroOrOmittedLeavesItUnset`, `BalanceSchemaIT.precisionMustBePositiveAndOnceFixedNeverChanges` | New |
| (new) allocation strategy and lineage rules (01 §3.2) | `BalancesIT.allocationStrategyIsUppercasedAndLineageNeedsAnIdentity`, `BalanceSchemaIT.allocationStrategyIsOneOfTheThree` | New |
| (new) BAL-1..3 CHECK constraints | `BalanceSchemaIT.theDatabaseRejectsEveryWriteThatBreaksTheBalanceEquations` | New |
| (new) immutable currency, created metric | `BalanceSchemaIT.currencyNeverChangesAfterCreation`, `BalancesIT.currencyIsNotAnUpdatableField`, `everyCreatedBalanceIsCounted` | New (01 §3.2, 09 §2) |
| Tenant isolation (RLS) | `BalanceSchemaIT.tenantsCannotSeeOrChangeEachOthersBalances` | New (10 §6) |

## `model/model_test.go`, `model/precision_edge_test.go` (ticket 08)

| Go scenario | Java test | Status |
|---|---|---|
| `TestApplyPrecision`, `TestApplyPrecisionWithEmptyAmount`, `TestApplyPrecision_EdgeCases` (all cases) | `MoneyTest.anAmountConvertsExactlyToMinorUnits`, `aFinerAmountRoundsHalfAwayFromZero`, `aMissingOrZeroPrecisionMeansOne`, `theDecimalAmountIsExactAndPlain`, `aRoundTripThroughTheDecimalAmountIsLossless` | Ported; "amount finer than precision" rounds half away from zero (AM-4) instead of Jblink's suspected corruption. "negative precise amount" is refused at validation (AM-7) |
| `TestTransaction_HashTxn`, `TestHashTxn_StabilityAndSensitivity` | `TransactionPreparationTest.theHashIsSha256HexOfTheConcatenatedFields`, `theAmountIsHashedAsGoFormatsItsFloat`, `theHashIsDeterministicAndSensitiveToEachField` | Ported; amounts differing beyond 6 decimals do not collide |
| `TestCanProcessTransaction`, `TestCanProcessTransaction_OverdraftBoundary` (all cases) | `FundsCheckTest.theFundsCheckFollows03Section6` | Ported; the "float-hostile overdraft limit" case passes (AM-8 decimal math). Rows for the queued-debit term with inflight debits and overdraft added by ticket 16 (D-14) |
| `TestUpdateBalances`, `TestUpdateBalances_CreditEqualsDebit`, `TestUpdateBalances_Conservation` | `BalanceAmountsTest` (incl. the jqwik BAL-1/BAL-2 conservation property) | Ported |
| `TestTransaction_Validate` | `TransactionsIT.anInvalidRequestIs400WithTheLegacyErrorsKey` (zero and negative amounts) | Ported |
| `TestPrecisionBankersRound` | — | Not ported: the split allocation is exact decimal arithmetic and never rounds floats |

## `api/transaction_queue_durability_test.go`, `queue_test.go`, `queue_recovery_test.go` (ticket 13: queued accept and outbox)

| Go scenario | Java test | Status |
|---|---|---|
| `TestQueuedTransactionIsSavedBeforeAnswer` | `QueuedTransactionsIT.aQueuedTransactionIsSavedBeforeTheAnswer`, `QueuedTransactionServiceIT.aQueuedTransferIsSavedWithItsEnqueueEventBeforeItReturns` | Ported; the ENQUEUE outbox row commits with the QUEUED parent (TE-1) |
| `TestQueuedTransactionDuplicateReferenceConflicts` | `QueuedTransactionsIT.aRepeatedReferenceReplaysOrConflicts`, `QueuedTransactionServiceIT.aRepeatedReferenceReplaysTheQueuedParentOrConflicts`, `concurrentIdenticalRequestsStoreOneParent` | Ported with D-13: the same body replays (200), a different body is 409 `TXN_IDEMPOTENCY_MISMATCH` |
| `TestQueuedTransactionWithUnknownBalanceIsNotAccepted` | `QueuedTransactionsIT.aTransactionWithAnUnknownBalanceIsNotAccepted`, `QueuedTransactionServiceIT.aRequestTheSyncPathWouldRefusePersistsNothing` | Ported |
| `TestEnqueueImmediateTransactionSuccess` | `QueuedTransactionEnqueueIT.anAcceptedTransferIsPublishedToItsSourcePartition` | Ported onto the Redis Stream `ledger:q:txn:{p}` (ADR 0001) |
| `TestCreateQueueCopyDoesNotShareMetadata` | `QueueCopiesTest.theQueueCopyDoesNotShareMetadata` | Ported |
| `hashBalanceID` partitioning | `PartitionsTest` | Ported; unsigned FNV-1a as in Go |
| (new) atomic QUEUED row and outbox row | `QueuedTransactionServiceIT.theQueuedRowAndItsEventCommitOrRollBackTogether` | New (TE-1, D-2) |
| (new) outbox delivers after commit when the immediate publish failed | `OutboxRedisOutageIT` (Toxiproxy) | New (10 §4, CG-5) |
| (new) relay claim, backoff, failed, order, purge, metrics | `OutboxRelayIT` (two concurrent relays never double-claim) | New (04 §8) |
| (new) outbox RLS and dedup | `OutboxSchemaIT` | New (10 §6) |

## `cmd/workers_lifecycle_test.go`, `queue_test.go` (ticket 14: partition worker with lease)

| Go scenario | Java test | Status |
|---|---|---|
| `TestProcessTransaction_AppliesQueuedTransaction` | `QueuedTransactionProcessorIT.aTaskAppliesTheQueueCopyAndLeavesTheParentQueued`, `QueuedWorkerIT.theWorkerSettlesAQueuedTransferInTheRequestsTrace` | Ported; the worker writes `<ref>_q` and the parent stays QUEUED (03 §2) |
| `TestProcessTransaction_DuplicateReferenceAcks` | `QueuedTransactionProcessorIT.aRedeliveredOrRepublishedTaskIsAcknowledgedWithoutASecondEffect` | Ported (CG-2) |
| `TestProcessTransaction_MalformedPayload` | `PartitionWorkerIT.aMalformedEntryIsLeftPendingAndThePartitionKeepsGoing`, `RetryRejectPolicyIT.anUnreadableEntryIsDeadLetteredCountedAndThePartitionKeepsGoing` | Ported; the default policy moves it to `ledger:q:dlq` and counts it (ticket 15) |
| `TestProcessTransaction_InsufficientFundsRejects` | `QueuedTransactionProcessorIT.anInsufficientFundsTaskFailsWithoutWritingAnything`, `QueuedTransactionRejecterIT.aRejectedTaskWritesTheRejectedCopyAndItsWebhookAndLeavesBothBalancesUnchanged`, `RetryRejectPolicyIT.anInsufficientFundsTransferIsRejectedAtOnceAndNoBalanceMoves` | Ported (ticket 15): REJECTED `<ref>_q`, reason in `meta_data.jblink_rejection_reason`, balances unchanged |
| `TestRunWorkers_LifecycleStartsAndShutsDown` | `PartitionWorkerIT.aLoneInstanceLeasesEveryPartitionAndAGracefulStopReleasesThem` | Ported; graceful stop finishes the message in progress and releases the leases (09 §5) |
| (new) one holder per partition, lease budget `ceil(N/instances)+1` | `PartitionWorkerIT.twoInstancesShareThePartitionsWithOneHolderEach`, `LeaseBudgetTest` | New (04 §4) |
| (new) strict FIFO per partition, BAL-1 | `PartitionWorkerIT.queuedDebitsFromOneSourceAreAppliedInAcceptanceOrder` | New (10 §4, D-4) |
| (new) kill the lease holder mid-stream | `PartitionWorkerIT.whenTheLeaseHolderDiesItsPartitionsMoveAndNothingIsLostOrDoubled` | New (10 §4) |
| (new) queued split legs and their `_q` copies | `QueuedTransactionProcessorIT.aQueuedSplitQueuesEachLegAndTheWorkerAppliesEachLegsCopy`, `QueuedWorkerIT.aQueuedSplitSettlesEachLegThroughItsOwnQueueCopy` | New (03 §3 step 7) |
| (new) outbox order per aggregate across relays and the fast path | `OutboxRelayIT.aBackingOffEventHoldsBackTheLaterEventsOfItsAggregate`, `theFastPathNeverOvertakesAnEarlierUndeliveredEvent` | New (D-4, 04 §8) |
| (new) `/actuator/queues`, worker metrics, consume span continues `traceparent` | `QueuedWorkerIT.operatorsSeeThePartitionsAndTheWorkerMetrics`, `theWorkerSettlesAQueuedTransferInTheRequestsTrace` | New (09 §2) |
| (new) worker status mapping | `QueueCopiesTest.theWorkerMapsQueuedToAppliedOrInflight` | New (03 §2) |

## `queue_test.go`, `queue_enqueue_test.go` (ticket 18: scheduled transactions)

| Go scenario | Java test | Status |
|---|---|---|
| `TestEnqueueScheduledTransaction` | `ScheduledEnqueueIT.testEnqueueScheduledTransaction` | Ported; the parent is SCHEDULED and its task waits in the ZSET `ledger:q:delayed` carrying `tenant_id` (ADR 0001) |
| `TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor` | `ScheduledEnqueueIT.testEnqueue_ScheduledTransactionIsScheduledAtScheduledFor`, `ScheduledTransactionsIT.aScheduledForInThePastIsDueOnTheNextTick` | Ported; score = `scheduled_for` in epoch-ms, nothing on the partition stream until due; a past time is due on the mover's next tick |
| (new) not applied before its time, applied shortly after, on an injected `Clock` | `ScheduledTransactionsIT.aScheduledTransferIsAppliedOnlyOnceItsTimeArrives`, `DelayedMoverIT.anEntryIsNotMovedBeforeItsTimeAndIsMovedOnTheFirstTickAfter` | New (10 §3); `<ref>_q` APPLIED, the parent stays SCHEDULED (03 §2) |
| (new) two mover instances never double-move | `DelayedMoverIT.twoMoverInstancesNeverMoveAnEntryTwice` | New (04 §3.1, §2): leader lock plus an atomic ZREM + XADD script |
| (new) replay with `scheduled_for` in the fingerprint | `ScheduledTransactionsIT.aRepeatedScheduledRequestReplaysAndADifferentScheduleIsAMismatch` | New (03 §3.1, D-13) |
| (new) scheduled split legs | `ScheduledTransactionsIT.aScheduledSplitAppliesEachLegOnceDue` | New (03 §3 step 7) |
| (new) delayed depth and mover lag metrics | `DelayedMoverIT.depthAndLagAreExported`, `ScheduledTransactionsIT.theDelayedDepthAndMoverLagAreExported` | New (09 §2) |
| (new) flush Redis, the scheduled transaction still applies | `RedisRestartRecoveryIT.aScheduledTransactionStillAppliesAfterRedisIsFlushed` | New (ticket 17): the sweeper re-enqueues it once overdue by more than `scheduled-grace` (04 §5) |

## `api/transaction_api_test.go`, `transaction_core_coverage_test.go`, `transaction_test.go` (ticket 08: sync path)

| Go scenario | Java test | Status |
|---|---|---|
| Record with `skip_queue` (applied row, both balances moved) | `TransactionsIT.aSyncTransactionAnswers201WithTheAppliedRow`, `aPreciseAmountComesBackWithItsExactDecimal`, `TransactionServiceIT.aSyncTransferIsAppliedToBothBalancesInOneStep` | Ported |
| Validation cases (`ValidateRecordTransaction`: amounts, precision, required fields, same balance, dates) | `TransactionsIT.anInvalidRequestIs400WithTheLegacyErrorsKey`, `jblinksAmountMessagesAreKept` | Ported; codes per ticket 08 (`TXN_INVALID_AMOUNT`, `TXN_PRECISION_NOT_INTEGER`, else `TXN_VALIDATION_ERROR`) |
| Insufficient funds / overdraft limit | `TransactionsIT.fundsAndOverdraftFailuresUseJblinksMessages`, `TransactionServiceIT.insufficientFundsPersistNothing` | Ported; message per ruling 6 |
| Duplicate reference (`TestRecordTransaction`, `TestQueuedTransactionDuplicateReferenceConflicts` on the sync path) | `TransactionDuplicateReferenceIT` (replay off), `TransactionServiceIT.aDuplicateReferenceIsRefusedWithJblinksMessage` | Ported (ticket 09) |
| (new) idempotent replay (TE-2a/b/c, D-13) | `TransactionReplayApiIT`, `TransactionReplayIT`, `RequestFingerprintTest` | New (ticket 09) |
| `getOrCreateBalanceByIndicator` (indicator source/destination, race) | `TransactionsIT.anIndicatorSourceIsCreatedInTheGeneralLedger`, `TransactionServiceIT.concurrentFirstUsesOfAnIndicatorShareOneBalance` | Ported |
| `setTransactionMetadata` (server-owned flags) | `TransactionPreparationTest.flagsThatAreOnAreSetTrueAndFlagsThatAreOffAreRemoved`, `theOverdraftLimitIsStoredOnlyWithAllowOverdraftAndAPositiveLimit`, `TransactionsIT.aSyncTransactionAnswers201WithTheAppliedRow` | Ported |
| Lock contention (`acquireLock`, `internal/lock/lock_test.go`) | `RedissonBalanceLockerIT`, `TransactionsIT.aBalanceLockedElsewhereIs423WithRetryAfterAndNothingIsPersisted`, `TransactionServiceIT.aLockTimeoutIsResourceLockedAndPersistsNothing` | Ported; 423 with `Retry-After: 1` is new (04 §2) |
| Concurrent sync debits / crossing pairs / hot destination | `TransactionConcurrencyIT` | Ported (10 §4) |
| Queued, inflight, split, refund, bulk, dry-run and hook scenarios | Tickets 09-20 | Pending |
| (new) currency and precision mismatch (D-1, D-15) | `TransactionsIT.currencyAndPrecisionMismatchesAreValidationErrors`, `TransactionServiceIT.aCurrencyMismatchIsRejectedAndNothingMoves`, `aPrecisionMismatchIsRejected` | New |
| (new) immutability, journal, reference uniqueness, RLS (TXN-1, TXN-4, 02 §2.7-§2.8) | `TransactionSchemaIT` | New (10 §4, §6) |
| (new) metrics (09 §2) | `TransactionServiceIT.appliedAndRejectedTransactionsAreCounted`, `aLockTimeoutIsResourceLockedAndPersistsNothing` | New |

## `model/transaction_test.go`, `transaction_split_attribution_test.go`, `mutation_killers_test.go` (ticket 10)

| Go scenario | Java test | Status |
|---|---|---|
| `TestCalculateDistributionsPrecise` (all cases) | `SplitAllocationTest.jblinksDistributionCasesGiveJblinksAmounts` | Ported |
| `TestSplitTransactionPrecise` | `SplitAllocationTest.aSplitGivesOneLegPerIdentifierInRequestOrder` | Ported |
| `TestSplitTransactionPrecise_AttributesLegsToTheirOwnEntry`, `_DestinationsAttributedToTheirOwnEntry` | `SplitTransactionsIT.aDestinationSplitCreditsEachLegAndAnswersWithTheOriginal`, `aSourceSplitDebitsEachLegIncludingAnIndicator` | Ported over HTTP |
| `TestSplitTransactionPrecise_ReferencesAreStable`, `_PreservesInputOrder` | `SplitAllocationTest.legsKeepTheCallersOrderOnEveryRun`, `SplitTransactionsIT.aDestinationSplitCreditsEachLegAndAnswersWithTheOriginal` (`<ref>_n` taken) | Ported; suffix `_n` per 03 §1 |
| `TestSplitTransactionPrecise_RepeatedIdentifierEmitsOneLeg` | `SplitAllocationTest.aRepeatedIdentifierEmitsOneLegWithTheMergedAmount` | Ported |
| `TestSplit_ExactlyHundredPercentAllowed`, `TestSplit_FixedAmountEqualToRemainingAllowed` | `SplitAllocationTest.exactlyOneHundredPercentIsAllowed`, `aFixedAmountEqualToTheTotalIsAllowed` | Ported |
| `validateDistributionsNotNegative`, `splitOnOneSideValidation`, `sameBalanceValidation` (`api/model`) | `SplitTransactionsIT.anInvalidSplitIs400WithTheLegacyErrorsKey` | Ported |
| (new) tie-breaking, zero leg, invalid allocations | `SplitAllocationTest.tiesForLargestGoToTheFirstInRequestOrder`, `anInvalidDistributionIsRefused`, `SplitTransactionsIT.aZeroLegIsNotPersisted`, `anImpossibleAllocationIs400InvalidDistribution` | New (03 §5) |
| (new) SP-1, determinism, BAL-1/BAL-2 after split sequences | `SplitAllocationPropertiesTest` (jqwik) | New (10 §4) |
| (new) sync split retry, failing leg | `SplitTransactionsIT.aRetriedSyncSplitIs409OnTheFirstLegsReference`, `aFailingLegReturnsItsError` | New (03 §3.1) |

## `api/transaction_query_api_test.go`, `database/transactions_test.go` get/filter cases (ticket 11)

| Go scenario | Java test | Status |
|---|---|---|
| `TestGetAllTransactionsAPI` (default pagination, bad limit coerced, query param filter, malformed filter) | `TransactionQueriesIT.theListPagesByTwentyWithQueryFilters` | Ported; a limit above 100 is clamped to 100 |
| `TestGetTransactionByID` (existing, nonexistent) | `TransactionQueriesIT.aTransactionIsReadBackById`, `anInflightFlagInMetaDataIsLiftedToTheTopLevel` | Ported |
| `TestGetTransactionByReference` (existing, unknown) | `TransactionQueriesIT.aTransactionIsReadBackByItsExactReference` | Ported; adds the `<ref>_q` queue-copy lookup (11 §6) |
| `TestFilterTransactions` (reference eq, include count, malformed body, invalid operator) | `TransactionQueriesIT.theFilterAppliesTheTransactionWhitelist` | Ported |
| `TestGetTransaction_NullParentDoesNotFailScan`, `TestGetTransactionByRef_NullParentDoesNotFailScan`, `TestGetAllTransactions_NullParentDoesNotFailScan` | `TransactionQueriesIT.aTransactionIsReadBackById`, `theListPagesByTwentyWithQueryFilters` | Ported (`parent_transaction` is `""`) |
| `TestGetAllTransactionsWithFilterAndOptions_ReturnsPrecision`, `_IncludeCountReturnsPrecision`, `_ReturnsParentTransaction` | `TransactionQueriesIT.theFilterAppliesTheTransactionWhitelist`, `theListPagesByTwentyWithQueryFilters` | Ported |
| `TestBuildBalanceIdCondition`, `buildIndicatorCondition` | `TransactionFilterSchemaTest`, `TransactionQueriesIT.theIndicatorFieldMatchesEitherSidesBalance` | Ported |
| (new) RLS on reads and metadata, scopes (07 §5), bounded numeric filter operands | `TransactionQueriesIT.anotherTenantSeesNoneOfIt`, `scopesGateTheReadsAndTheMetadataPath`, `TransactionFilterSchemaTest.numbersOutsideTheBoundedWindowAreRefused` | New |

## `metadata_test.go`, `api/metadata_test.go`, `database/metadata_test.go` (ticket 11)

| Go scenario | Java test | Status |
|---|---|---|
| `TestGetEntityTypeFromID` | `MetadataEntitiesTest.theEntityComesFromThePrefix`, `anUnknownOrUnwiredPrefixIsUnsupported`, `aMalformedIdIsInvalid` | Ported; `idt_`/`bulk_` are `META_UNSUPPORTED_ENTITY` until tickets 29 and 23; an unknown prefix is `META_UNSUPPORTED_ENTITY` (05 §9), not Jblink's message-classified `META_INVALID_ENTITY_ID` |
| `TestMergeMetadata`, `TestMergeMetadataDoesNotMutateInputs` | `MetadataServiceIT.aLedgerPatchIsMergedOverTheStoredKeys`, `aBalancePatchIsMergedShallowly`, `thePatchIsNotModified`, `MetadataEntitiesTest.transactionPatchesLoseTheServerOwnedFlagsWithoutMutatingTheInput` | Ported (the merge runs in SQL) |
| `TestUpdateMetadata_TransactionIgnoresOverdraftLimit`, `TestUpdateTransactionMetadata_ExecutionFlagsStay_RealDB` | `MetadataServiceIT.aTransactionPatchCannotChangeTheServerOwnedFlags`, `TransactionQueriesIT.metadataIsMergedOverTheStoredKeys` | Ported |
| `TestUpdateMetadata_ConcurrentUpdatesEachCarryOwnCommit`, `TestUpdateLedgerMetadata_ConcurrentKeys_RealDB`, `TestUpdateMetadata_SequentialUpdatesPreserveEachCommit` | `MetadataServiceIT.concurrentUpdatesOfOneEntityKeepEveryKey` | Ported (ledger, balance, transaction) |
| `TestUpdateTransactionMetadata_BulkScope_RealDB` (child rows) | `MetadataServiceIT.childRowsOfATransactionAreMergedToo` | Ported for `txn_` parents; `bulk_` scope is ticket 23 |
| api `TestUpdateMetadata` (missing entity ID, invalid JSON, missing `meta_data`) | `TransactionQueriesIT.metadataErrorsUseTheMetaCodes` | Ported (`GEN_MALFORMED_REQUEST`) |
| Webhook and index scenarios (`*EmitsWebhook*`, `*Index*`, `TestMetadataUpdatedEventName`) | `MetadataServiceIT.eachCommittedUpdatePublishesTheHookEvent` publishes `MetadataUpdated`; `WebhookOutboxIT.aMetadataUpdateWritesEntityMetadataUpdated` | Webhook ported (ticket 26); index pending (ticket 33) |
| Identity scenarios (`idt_` resolves to identities, `identity.metadata.updated`) | `IdentityServiceIT.theMetadataEndpointResolvesIdentitiesAndPublishesTheUpdate`, `MetadataEntitiesTest.theEntityComesFromThePrefix` | Ported (ticket 29) |

## `transaction_test.go` inflight cases, `api/inflight_reference_test.go`, `api/inflight_queue_test.go` (ticket 20)

| Go scenario | Java test | Status |
|---|---|---|
| `TestInflightTransactionFlowWithSkipQueue` | `TransactionsIT.aSyncHoldAnswers201Inflight`, `TransactionServiceIT.aSyncHoldIsStoredInflightAndMovesOnlyTheInflightSums` | Ported (IF-1, TE-3) |
| `…ThenCommit` | `InflightServiceIT.aFullCommitWritesAnAppliedChildAndMovesTheHoldIntoTheBalances` | Ported |
| `…ThenPartialCommit` | `InflightServiceIT.partialCommitsSettleTheHoldStepByStep` | Ported |
| `…ThenPartialCommitThenVoid` | `InflightServiceIT.aVoidAfterAPartialCommitReleasesTheRemainder` | Ported |
| `…ThenVoid` | `InflightServiceIT.aVoidReleasesTheWholeHold` | Ported |
| `TestTwoInflightTransactionsCommitOneVoidCommitted` | `InflightServiceIT.twoHoldsCommitOneVoidTheOtherAndTheCommittedOneCannotBeVoided` | Ported |
| `TestInflightTransactionWithOvercommitValidation`, `…WithPartialOvercommitValidation` | `InflightServiceIT.overcommitsAreRefusedAndChangeNothing`, `InflightSettlementTest` | Ported |
| `TestInflightTransactionWithOverdraftOnCommit` | `InflightServiceIT.aQueuedHoldThatWasNeverAppliedCannotBeCommitted` | Ported; the REJECTED copy itself is ticket 15 |
| `TestCommitWorkerFullFlow`, `TestVoidWorkerFullFlow` | `InflightServiceIT.aQueuedCommitIsAppliedByTheWorkerAndASecondOneWhilePendingIs409`, `aQueuedVoidIsAppliedByTheWorker`, `InflightWorkerIT` | Ported onto `ledger:q:inflight-commit` |
| `TestInflightTransactionFlowAsyncPolled` | `InflightWorkerIT.aQueuedHoldIsCommittedAndVoidedByTheWorkers`, `InflightServiceIT.aQueuedHoldIsCommittedThroughItsParentsId` | Ported |
| `TestInflightCommitRejectsNonPositivePreciseAmount` | `InflightTransactionsIT.aNonPositivePreciseAmountIsRefused` | Ported |
| `api/inflight_reference_test.go` (all seven) | `InflightTransactionsIT.aRepeatedCommitReferenceIsReplayed`, `aReusedReferenceWithAnotherAmountIs409`, `distinctReferencesBothApply`, `aQueuedRepeatOfASettledReferenceIsAnsweredSynchronously`, `aQueuedReuseWithAnotherAmountIs409`, `concurrentRepeatsApplyOnce`, `aRepeatedVoidReferenceIsReplayed` | Ported |
| `TestInflightCommit_QueuedByDefault` | `InflightTransactionsIT.aCommitIsQueuedByDefault` | Ported |
| `TestInflightCommit_QueuedMultiSourceParent`, `_QueuedMultiDestinationParent` | `InflightTransactionsIT.aQueuedCommitOfASplitParentIsAccepted`, `InflightServiceIT.anActionOnASplitSettlesEveryLeg` | Ported; `_QueuedBulkBatchParent` in ticket 24 (below) |
| `TestRunInflightActionByParent_PartialCommitIdempotent` | `InflightServiceIT.aRedeliveredQueuedPartialCommitAppliesOnce` | Ported |
| (new) N identical commits with one reference | `InflightServiceIT.concurrentIdenticalCommitsApplyOnce`, `aQueuedActionAndASyncRepeatOfItsReferenceApplyOnce` | New (10 §4) |
| (new) outbox rows and metrics per commit/void | `InflightServiceIT.commitsAndVoidsWriteTheirOutboxRowsAndAreCounted` | New (09 §2) |
| (new) client-planted `QUEUED_PARENT_TRANSACTION` | `InflightServiceIT.aClientPlantedQueuedParentLinkHasNoEffectOnAnotherHoldsAction`, `MetadataEntitiesTest`, `TransactionPreparationTest` | New (security) |

## `cmd/workers_lifecycle_test.go`, `queue_enqueue_test.go` inflight timers (ticket 21: auto-commit and auto-expiry)

Jblink's `transaction_inflight*_test.go` has no expiry or auto-commit scenarios; they live in the files above.

| Go scenario | Java test | Status |
|---|---|---|
| `TestProcessInflightCommitAndExpiry` (commit, expiry voids) | `InflightTimerServiceIT.anAutoCommitCommitsTheRemainder`, `anExpiryVoidsTheHold`, `InflightTimersIT.aSyncHoldIsVoidedAtItsExpiryDate`, `aQueuedHoldIsCommittedAtItsCommitDate` | Ported |
| `TestProcessInflightCommitAndExpiry` (malformed payload) | `InflightTimerTest.malformedFieldsAreRefused` (the consumer acknowledges and drops it) | Ported |
| `TestProcessInflightExpiry_CommittedQueuedHoldLeavesOtherHold` | `InflightTimerServiceIT.aQueuedHoldsTimerTargetsItsQueueCopyAndLeavesOtherHolds`, `aTimerOnASettledHoldIsAcknowledgedWithoutEffect` | Ported; the timer targets the queue copy, so it never fires before the money is held |
| `TestQueueInflightExpiry_ScheduledExactlyAtExpiryTime` | `InflightTimerSchedulerIT.aTimerWaitsInItsOwnZsetUntilDueThenMovesToTheExpiryStream`, `InflightTimerTest.theDelayIsMeasuredOnTheInjectedClockAndNeverNegative` | Ported (ZSET `ledger:q:inflight-delayed`) |
| `TestQueueInflightExpiry_ZeroExpiryDateIsSkipped` | `InflightTimerServiceIT.aHoldWithoutDatesOrANonInflightRowRecordsNoTimer` | Ported |
| `TestQueueInflightExpiry_DuplicateTransactionIDConflicts` | `InflightTimerSchedulerIT.aRepeatedScheduleKeepsOnePendingTimer` | Ported (RSetCache `ledger:q:inflight-expiry:scheduled`) |
| `TestQueueInflightExpiry_PastExpiryBecomesImmediatelyPending` | `InflightTimerSchedulerIT.aRescheduleBypassesTheDedupAndAPastDateIsDueAtOnce` | Ported |
| (new) partial commit then expiry | `InflightTimerServiceIT.anExpiryAfterAPartialCommitVoidsOnlyTheRemainder`, `InflightTimersIT.aPartiallyCommittedHoldHasOnlyItsRemainderVoided` | New (IF-2, IF-4) |
| (new) timer versus manual void | `InflightTimerServiceIT.aTimerAndAManualVoidRacingApplyOnce`, `aTimerWaitsForAPendingQueuedAction`, `InflightTimersIT.aHoldVoidedByHandBeforeItsExpiryIsLeftAlone` | New (04 §2, IF-8) |
| (new) redelivered timer | `InflightTimerServiceIT.aRedeliveredTimerAppliesOnce`, `InflightTimerSchedulerIT.theConsumersRunDueTimersAndRedeliverRetryableOnes` | New (CG-2) |
| (new) tenant scoping | `InflightTimerServiceIT.aTimerOnlyTouchesItsOwnTenant` | New (07 §2) |
| (new) Redis lost a timer | `InflightTimerServiceIT.overdueTimersWithoutAResolvingChildAreRequeued` (the `InflightTimerRecovery` hook) | Hook only; ticket 17's sweeper calls it |

## `cmd/workers_test.go`, `transaction_rejection_test.go` (ticket 15: retry and reject policy)

| Go scenario | Java test | Status |
|---|---|---|
| `TestHasReachedMaxRetryAttempt` | `FailureClassifierTest.hasReachedMaxRetryAttempt`, `aMaxOfZeroNeverStopsRetrying` | Ported |
| `TestShouldRejectLockContentionImmediately` | `FailureClassifierTest.shouldRejectLockContentionImmediately`, `lockContentionIsRetriedOrRejectedAtOnceByPolicy` | Ported; contention is `GEN_RESOURCE_LOCKED`, not a message match (D-3) |
| `TestRejectTransaction_QueuesPostTransactionHook` (rejection half) | `QueuedTransactionRejecterIT.aRejectedTaskWritesTheRejectedCopyAndItsWebhookAndLeavesBothBalancesUnchanged` | Ported: REJECTED status, reason, and a `WEBHOOK transaction.rejected` outbox row in the same DB transaction. The POST_TRANSACTION hook half is ticket 27 |
| `recordQueuedTransaction` retry/reject table (04 §3.4) | `FailureClassifierTest` | Ported |
| (new) poison message leaves its partition (ADR 0002) | `RetryRejectPolicyIT.aPoisonTransactionLeavesItsPartitionAndIsAppliedFromTheRetryStreamLater` | New |
| (new) competing queued debits, loser REJECTED, no double spend (CG-1) | `RetryRejectPolicyIT.twoQueuedDebitsCompeteAndTheLoserIsRejectedWithNoDoubleSpend` | New |
| (new) per-tenant `insufficient_fund_retries` (09 §1) | `RetryRejectPolicyIT.aTenantThatRetriesInsufficientFundsGetsTheDebitAppliedOnceFundsArrive` | New |
| (new) rejection is idempotent (CG-2) | `QueuedTransactionRejecterIT.aTaskAlreadySettledIsNotRejectedAgain`, `aTaskWithoutAQueuedParentCannotBeRejected` | New |
| (new) retry backoff | `RetryBackoffTest` | New (base 1 s, max 5 min, jitter) |

## `queue_recovery_test.go`, `queue_recovery_zero_amount_test.go`, `queue_backpressure_test.go`, `api/transaction_query_api_test.go` recover cases (ticket 17: recovery, sweeper, backpressure)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRecoverWithThreshold_CountsOnlySuccessfulRecoveries` | `QueueRecoveryTest.testRecoverWithThreshold_CountsOnlySuccessfulRecoveries` | Ported; `recovered` counts settled rows (applied, already processed, rejected), the failure stays QUEUED |
| `TestProcessStuckTransaction_RejectsWhenOverdraftLimitExceeded` | `QueueRecoveryTest.testProcessStuckTransaction_RejectsWhenOverdraftLimitExceeded`, `QueueRecoveryIT.aReplayOverItsOverdraftLimitIsRejected` | Ported; matched by `TXN_INSUFFICIENT_FUNDS` plus Jblink's fixed message (D-3) |
| `TestProcessStuckTransaction_OverdraftSentenceAloneIsNotRejected` | `QueueRecoveryTest.testProcessStuckTransaction_OverdraftSentenceAloneIsNotRejected` | Ported |
| `TestProcessStuckTransaction_RejectFailureRemainsRetryable` | `QueueRecoveryTest.testProcessStuckTransaction_RejectFailureRemainsRetryable` | Ported; no metadata write, the parent stays in the stuck set |
| `TestQueueTransaction_RejectsZeroAmount` | `QueueRecoveryIT.testQueueTransaction_RejectsZeroAmount` | Ported (`TXN_INVALID_AMOUNT`, nothing persisted) |
| `TestRecoverZeroAmountQueuedTransactionWritesRejectedChild` | `QueueRecoveryIT.testRecoverZeroAmountQueuedTransactionWritesRejectedChild`, `QueueRecoveryTest.aZeroAmountIsRejectedWithoutAReplay` | Ported |
| `TestProcessStuckTransaction_UsesCoalescingBeforeDirectReplay`, `_UsesHotLaneCoalescingWhenMarkedHot`, `_FallsBackToDirectReplayWhenBatchNotHandled` | `CoalescingRecoveryIT.recoveryReplaysStuckRowsAsOneBatch`, `recoveryFallsBackToTheSinglePathWhenNoBatchForms`, `HotLaneRecoveryIT.aLostHotLaneEntryIsRecoveredOnceAndALateRedeliveryHasNoEffect` | Ported (ticket 19); recovery replays through `QueuedTransactionProcessor`, which tries a batch (or the hot lane) before the single path |
| `TestProcessStuckTransaction_MetadataUpdateFailureKeepsTxnRetryable` | `QueueRecoveryTest.attemptsAreCountedFromTheStoredMetadata` (attempt bookkeeping) | Partly: a failed metadata write is logged and the parent stays QUEUED |
| Atomic batch rejection in recovery | `BulkTransactionServiceIT.recoveryRejectsTheStuckItemsOfAFailedAtomicBatch`, `recoveryReplaysTheStuckItemsOfAHealthyAtomicBatch` | Ported (ticket 23, via `AtomicBatchCheck`) |
| `TestParseRedisMemoryInfo` | `QueueBackpressureTest.testParseRedisMemoryInfo` | Ported |
| `TestEvaluateBackpressureRejectsHighMemory`, `TestEvaluateBackpressureAllowsHealthyMemory` | `QueueBackpressureTest` (same names) | Ported on a stub memory probe |
| `TestAssertEnqueueAllowedDisabled` | `QueueBackpressureTest.testAssertEnqueueAllowedDisabled` | Ported |
| `TestRecoverQueuedTransactions` | `TransactionRecoveryIT` | Ported; a threshold below 2m is 400 `GEN_VALIDATION_ERROR` (ticket 17) where Jblink clamps it |
| (new) Redis restart, recovery and the sweeper re-drive every row to one queue copy (10 §4) | `RedisRestartRecoveryIT.afterARedisRestartRecoveryAndTheSweeperReDriveEveryRowToExactlyOneQueueCopy` | New (Toxiproxy in front of a restarted Redis) |
| (new) Redis flushed, an overdue inflight still expires (04 §5, ticket 21 timers) | `RedisRestartRecoveryIT.anInflightExpiryTimerLostWithRedisStillVoidsTheHold` | New; the sweeper reschedules timers from `InflightTimerRecovery`, and the inflight workers re-create their consumer group after `NOGROUP` |
| (new) low `maxmemory` gives 503 and persists nothing (04 §7) | `QueueBackpressureIT` | New |
| (new) verdict cached for `check-interval`, fail-open counted | `QueueBackpressureTest.theVerdictIsCachedForTheCheckInterval`, `aFailingCheckFailsOpenAndIsCounted` | New |
| (new) per-tenant pending quota (07 §3) | `QueueRecoveryIT.aTenantAtItsPendingQuotaIsRefusedAndOthersAreNot` | New |
| (new) attempts tracked, rejected after `max-attempts` | `QueueRecoveryIT.aStuckQueuedTransactionIsReplayedOnceAndRecordsTheAttempt`, `aFailingReplayStaysQueuedUntilItsAttemptsRunOut` | New |
| (new) readiness `outboxLag` (09 §2) | `OutboxLagHealthIndicatorTest` | New |
| (new) Go-style durations | `GoDurationsTest` | New |

## `transaction_refunds_options_test.go`, `transaction_refunds_batch_test.go`, `transaction_core_coverage_test.go`, `transaction_test.go` and `api/transaction_refund_idempotence_test.go` refund cases (ticket 22)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRefundReference` | `RefundsTest.theReferenceIsTheOriginalIdWithTheRefundSuffix` | Ported |
| `TestPrepareRefundInheritsWithoutOptions`, `TestPrepareRefundKeepsSkipQueueBehaviour` | `RefundsTest.aRefundReversesTheOriginalAndInheritsItsDescriptionAndMetadata`, `skipQueueIsTheCallersChoice` | Ported |
| `TestPrepareRefundAppliesDescription`, `TestPrepareRefundEmptyOverridesAreIgnored` | `RefundsTest.aDescriptionReplacesTheOriginalsAndABlankOneIsIgnored` | Ported |
| `TestPrepareRefundMergesMetaData`, `TestPrepareRefundDoesNotMutateOriginalMetaData` | `RefundsTest.metadataIsMergedOverTheOriginalsWithNewKeysWinning`, `RefundServiceIT.theDescriptionAndMetadataOptionsApply` | Ported |
| `TestPrepareRefundCanOverrideInheritedInflight` | `RefundsTest.serverOwnedFlagsAreRewrittenFromTheRefundsOwnFlags` | Ported; the stored flags are server-owned (D-9), as Jblink's later `setTransactionMetadata` makes them |
| `TestPrepareRefundVoidOriginalStaysInflight` | `RefundsTest.theRefundOfAVoidIsInflight`, `RefundServiceIT.theRefundOfAVoidIsInflight` | Ported |
| `TestReconcileRefundBatchResults`, `TestNonSkippableRefundBatchErrors` | `RefundsTest.aParentRefund*`, `aFatalLegFailureIsTheAnswerAndAPartialRefundIsAConflict` | Ported; a partial refund with a fatal leg is `GEN_CONFLICT` by code (D-3) |
| `TestStandardTransactionRefund`, `TestRefundTransaction_RestoresSourceBalance`, `_DeterministicReference` | `RefundServiceIT.aSyncRefundOfAnAppliedTransactionMovesTheMoneyBack`, `RefundsIT.aSyncRefundMovesTheMoneyBackOnceAndASecondIs409` | Ported |
| `TestRefundWorkerFullFlow`, `TestRefundWorkerWithOptions` | `RefundServiceIT.aRefundIsQueuedByDefaultAndAppliedByTheWorker`, `RefundWorkerIT` | Ported |
| `TestRefundAlreadyRefundedTransaction`, `TestRefundTransaction_DoubleRefund`, `TestRefundTwiceDoesNotReverseTheRefund` | `RefundServiceIT.aSecondRefundIsRefusedAndDoesNotMoveMoney`, `RefundsIT.aSyncRefundMovesTheMoneyBackOnceAndASecondIs409` | Ported |
| `TestRefundTransaction_NonexistentFails` | `RefundServiceIT.anUnknownOrForeignTransactionIsNotFound`, `RefundsIT.anotherTenantsTransactionIsNotFound` | Ported |
| `TestRefundTransaction_RejectedTransactionFails`, `_RejectsNonRefundableStatus` | `RefundServiceIT.anInflightOrRejectedTransactionCannotBeRefunded`, `RefundsIT.unknownNonRefundableAndMalformedRequestsAreRefused` | Ported |
| `TestRefundTransaction_ConcurrentSingleWinner` | `RefundServiceIT.concurrentRefundsOfOneTransactionApplyOnce`, `RefundsIT.concurrentRefundsOverHttpApplyOnce` | Ported |
| `TestRefundQueuedThenRepeatDoesNotMoveBalances` | `RefundServiceIT.aRefundOfAQueuedTransactionWaitsBehindIt`, `aRefundOfAnAppliedQueuedTransactionRefundsItsQueueCopy` | Ported; a QUEUED row and its queue copy are one refund unit |
| `TestRefundStillRefundsSplitLegs`, `TestRefundParentCompletesAfterOneSplitLegRefunded` | `RefundServiceIT.refundingASplitRefundsEveryLegAndSkipsLegsAlreadyRefunded`, `RefundsIT.refundingASplitParentRefundsEveryLeg` | Ported (10 §4 "refund of a split") |
| `TestRefundParentCompletesAfterOneSplitLegRefundedQueued` | `RefundServiceIT.refundingAQueuedSplitRefundsTheAppliedLegCopies`, `RefundWorkerIT.aQueuedSplitIsRefundedThroughTheQueue` | Ported; legs are found by `parent_transaction`, never `meta_data` |
| `TestRefundWithoutBodyStillWorks` | `RefundsIT.aRefundWithoutABodyIsQueued` | Ported |
| `TestGetRefundableTransactionsByParentID_*`, `TestIsTransactionRefunded_*` (sqlmock) | Covered by the `RefundServiceIT` scenarios against PostgreSQL | Not applicable (no SQL mocks) |
| `TestDryRunRefundProjectsReversal` | `DryRunIT.aRefundDryRunProjectsTheReversalAndLeavesItRefundable`, `DryRunServiceIT.refundsAreProjectedAsTheRealRefund`; `RefundServiceIT.aDryRunIsNeverRefundedForReal` | Ported (ticket 25) |
| `TestWorker_AtomicBulkRefundKeepsTheBatchID`, `TestRollbackBatch_RefundsNonInflightBatch`, `TestCreateBulkTransactions_SkipQueueAtomicReportsAppliedRefunds` | Ticket 23 (see the ticket 23 section) | Ported |
| (new) a refund queued behind a QUEUED original waits for it and is rejected with it (CG-4) | `RefundServiceIT.aRefundOfAQueuedTransactionWaitsBehindIt`, `aRefundBehindARejectedOriginalIsRejected`, `RefundWorkerIT.aRefundRightBehindItsQueuedOriginalIsAppliedAfterIt` | New |
| (new) `transactions:write` scope (07 §5) | `RefundsIT.aReadOnlyKeyCannotRefund` | New |

## `transaction_batch_test.go`, `transaction_coalescing_coverage_test.go` (ticket 19)

| Go scenario | Java test | Status |
|---|---|---|
| `TestTryRecordQueuedTransactionBatchSkipsWithoutSiblingTransactions` | `QueuedCoalescingIT.aLeaderWithoutSiblingsIsAppliedAlone` | Ported |
| `TestTryRecordQueuedTransactionBatchFailsOpenOnDiscoveryError` | `QueuedCoalescingIT.aBatchLevelFailureFallsBackToTheLeaderAlone` | Ported (fails open at the write step) |
| `TestBuildQueuedCoalescingBatchFallsBackToSourceScope` | `QueuedCoalescingIT.withNoSiblingOnThePairTheSourceScopeIsTried` | Ported |
| `TestBuildQueuedCoalescingBatchFallsBackToDestinationScope` | `QueuedCoalescingIT.withNoSiblingOnThePairOrSourceTheDestinationScopeIsTried` | Ported |
| `TestValidateQueuedBatchTransactionReferenceUsesPrefetchedSet`, `TestQueuedBatchReferenceSets_Coverage` | `QueuedCoalescingIT.aSiblingWhoseCopyReferenceIsTakenIsLeftOut` | Ported (a taken copy reference drops that sibling instead of failing the batch) |
| `TestBatchReferenceCheckEnabled` | `CoalescingModesIT$PerReferenceCheckIT` | Ported |
| `TestQueuedCoalescingBatchSize_Coverage` | `CoalescingPropertiesTest` | Ported (above 10000 fails start-up) |
| `TestCanCoalesceQueuedTransaction_Coverage`, `TestCanCoalesceQueuedOriginal_Coverage` | `QueuedCoalescingIT.anAtomicSiblingIsNotCoalesced`, `aSiblingInAnotherCurrencyIsNotCoalesced`, `aRefundWaitingOnItsOriginalIsNotBatchApplied` | Ported |
| `TestValidateQueuedBatchCurrencies_Coverage`, `TestHotLaneCoalescing_CurrencyIsolation` | `QueuedCoalescingIT.aSiblingInAnotherCurrencyIsNotCoalesced` | Ported |
| `TestHotLaneCoalescing_EndToEnd` | `QueuedCoalescingIT.aLeaderAppliesItsQueuedSiblingsOnTheSamePairInOneBatch` | Ported (coalescing on; D-6 means the hot lane does not force batching) |
| `TestPrepareQueuedBatchTransaction_Coverage` | `QueuedCoalescingIT.aSiblingFailingItsFundsCheckIsRejectedAloneAndTheRestApply`, `anInflightSiblingIsHeldWithItsTimerInTheBatch` | Ported (a failing sibling is rejected alone, 03 §14) |
| `TestTryRecordQueuedTransactionBatch_GateBehavior` | `CoalescingModesIT$DisabledIT` | Ported |
| `TestCoalescingBalancesForTransaction_Coverage`, `TestCollectQueuedCoalescingBalanceIDs_Coverage` | Covered by the `QueuedCoalescingIT` batches | Not applicable (internal helpers) |
| `TestRestoreTransactionFlagsFromMetadata`, `TestOverdraftLimitSurvivesMetadataRoundTrip`, `TestUnlimitedOverdraftStoresNoLimit`, `TestCallerMetadataCannotSetOverdraftLimit` | Not applicable: flags are stored columns (D-9) | — |
| (new) ticket 16 queued checks inside a batch; ticket 15 outcomes; D-4 order; worker killed mid-batch; contention (10 §4) | `QueuedCoalescingIT.queuedChecksInABatchCountOnlyDebitsStillPending`, `aBatchedSiblingIsRefusedForItsSourcesPendingQueuedDebits`, `aLeaderFailingItsQueuedCheckFallsBackToItsOwnFailure`, `aSiblingLeftQueuedHoldsBackTheLaterSiblingsOfItsSource`, `aSiblingWhoseSourceHasAnEarlierPendingRowIsNotCoalesced`, `aWorkerDyingMidBatchCommitsNothingAndRedeliveryAppliesEachOnce`, `coalescingUnderContentionNeverDoubleSpends`, `CoalescingModesIT`, `ClassifiedSiblingFailuresTest` | New |
| `queue_recovery_test.go` `TestProcessStuckTransaction_UsesCoalescingBeforeDirectReplay` | `CoalescingRecoveryIT.recoveryReplaysStuckRowsAsOneBatch`, `aBatchKilledMidWayIsRecoveredOnceWithoutDoubleApplying`, `HotLaneRecoveryIT` | Ported |

## `internal/hotpairs/hotpairs_test.go`, `queue_enqueue_test.go` (ticket 19)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRecordContentionPromotesPair` | `HotLaneIT.theThresholdOfLockFailuresMarksThePairPromoting`, `lockFailuresOfQueuedTasksCountAgainstTheirPair` | Ported (ruling 9 keys, TTL as a Duration, D-6) |
| `TestHotPairLifecycle` | `HotLaneIT.aPairMovesThroughItsLifecycleAndBackToNormal`, `aHotPairWithoutContentionCoolsDownThroughItsHotBacklog` | Ported |
| `TestAssignQueueLaneDefaultsToNormal` | `HotLaneIT.aNormalPairIsEnqueuedToItsPartition`, `HotLaneDisabledIT` | Ported |
| `TestResolveQueueLanePromotesOnlyAfterNormalDrain` | `HotLaneIT.aPromotingPairMovesToTheHotLaneOnlyOnceItsPartitionBacklogIsDone` | Ported |
| `TestEnqueue_HotLaneRoutingAndLookup` | `HotLaneIT.aPromotingPairMovesToTheHotLaneOnlyOnceItsPartitionBacklogIsDone`, `theHotLaneIsConsumedByOneInstanceAtATime` | Ported (the lane is not looked up by id: the worker re-reads Postgres) |
| `TestQueueLaneFromMetadata` | Not applicable: the lane is not stored in `meta_data` | — |
| `TestIsLockContentionError` | `FailureClassifierTest` (`isLockContention` by error code, D-3) | Ported |
## `transaction_bulk.go`, `transaction_bulk_test.go`, `transaction_core_coverage_test.go`, `transaction_test.go` and `api/transaction_bulk_error_code_test.go` bulk cases (ticket 23)

| Jblink test | Java test | Status |
|---|---|---|
| `TestCreateBulkTransactions_SemaphoreSaturated` | `BulkTransactionServiceIT.theHundredAndFirstConcurrentAsyncBatchIsRateLimited` | Ported |
| `TestCreateBulkTransactionsSyncNonAtomic`, `...SyncAtomicSuccess` | `BulkTransactionServiceIT.aSyncBatchAppliesItsItemsInOrderUnderOneBatchId`, `BulkTransactionsIT.aSyncBatchIsAppliedInOrder` | Ported |
| `TestCreateBulkTransactionsNonAtomicPartialFailure` | `BulkTransactionServiceIT.aNonAtomicFailureKeepsTheEarlierItemsAndSaysSo` | Ported |
| `TestCreateBulkTransactionsAsync`, `...InflightAsync` | `BulkTransactionServiceIT.anAsyncBatchReportsItsOutcomeAsAWebhookEvent`, `BulkTransactionsIT.anAsyncBatchIsAcceptedAndProcessedInTheBackground` | Ported (outbox row; delivery is ticket 26) |
| `TestRollbackBatch_RefundsNonInflightBatch`, `TestRollbackBatch_VoidsInflightBatch` | `BulkTransactionServiceIT.anAtomicFailureRefundsAppliedItemsAndVoidsInflightOnes`, `BulkTransactionsIT.anAtomicSyncBatchWithMixedItemsIsRolledBack` | Ported |
| `TestCreateBulkTransactions_SkipQueueAtomicReportsAppliedRefunds` | `BulkTransactionServiceIT.anAtomicFailureReportsTheRefundsItApplied` | Ported |
| `TestRejectTransaction_AtomicBatchItemWaitsForTheMark` | `BulkTransactionServiceIT.aRejectionWaitsForTheBatchMark` | Ported |
| `TestWorker_AtomicBulkRefundKeepsTheBatchID` | `BulkTransactionServiceIT.aRejectedQueuedItemRollsBackItsAtomicBatch`, `BulkTransactionsIT.anAtomicQueuedBatchIsRolledBackByTheWorker` | Ported |
| `TestRecovery_StuckItemOfFailedAtomicBatchIsRejected` | `BulkTransactionServiceIT.recoveryRejectsTheStuckItemsOfAFailedAtomicBatch`, `recoveryReplaysTheStuckItemsOfAHealthyAtomicBatch` | Ported |
| `TestRecovery_LastItemOfAsyncAtomicBatchReportsTheBatch` | `BulkTransactionServiceIT.recoveryLandingTheLastItemOfAnAsyncAtomicBatchReportsTheBatch`, `aQueuedAsyncAtomicBatchIsReportedOnceItsItemsLand`, `RedisAtomicBatchMarksIT` | Ported; one outcome event per batch (03 §11 as built) |
| `TestBulkMissingBalanceReportsBalanceNotFound` | `BulkTransactionsIT.aMissingBalanceReportsBalanceNotFoundWithTheBatchId` | Ported |
| (carry-over) atomic split rolls back its legs (`transaction_queue.go:281`) | `BulkTransactionServiceIT.anAtomicSplitRollsBackItsEarlierLegsWhenALegFails`, `aNonAtomicSplitKeepsItsEarlierLegs` | Ported |
| (new) BK-1 limits, item validation (dry run or not), `transactions:write` | `BulkTransactionServiceIT.anEmptyOrOversizedBatchIsRefusedAndWritesNothing`, `BulkTransactionsIT.invalidBatchesAreRefusedBeforeAnythingIsWritten`, `aReadOnlyKeyCannotSubmitABatch` | New |
| Split items in a bulk request (`QueueTransaction` -> `handleSplitTransactions`, `registerQueuedAtomicBatchItem`) | `BulkTransactionServiceIT.aSyncBatchAppliesEachLegOfASplitItem`, `aQueuedBatchQueuesEachLegOfASplitItem`, `anAtomicBatchRollsBackTheLegsOfItsSplitItems`, `aRejectedLegRollsBackItsQueuedAtomicBatch`, `BulkTransactionsIT.aSplitItemIsRecordedOneItemPerLeg` | Ported; legs are items of the batch (`parent_transaction` = batch id) |
| (new) duplicate item reference fails the item | `BulkTransactionServiceIT.aDuplicateItemReferenceFailsThatItem` | New |
| (new) a batch failed by the worker mid-request applies no later sync item; failed after its last item it is rolled back | `BulkTransactionServiceIT.aMixedAtomicBatchAppliesNoSyncItemOnceAQueuedItemFailed`, `aBatchFailedAfterItsLastItemIsRolledBack` | New |
| (new) a failed-batch mark that cannot be saved never reports success | `BulkTransactionServiceIT.aMarkThatCannotBeSavedIsReportedAsAnIncompleteRollback` | New |
| (new) an acceptance failure of a queued atomic batch rejects its queued items | `BulkTransactionServiceIT.anAcceptanceFailureOfAQueuedAtomicBatchRejectsItsQueuedItems` | New |

## `transaction_inflight_bulk_test.go`, `api/transaction_bulk_inflight_test.go`, `api/inflight_queue_test.go` bulk-parent case (ticket 24)

| Go scenario | Java test | Status |
|---|---|---|
| `TestClassifyInflightError` (all cases) | `BulkInflightServiceIT.aMixedCommitBatchReportsEveryItemAndSettlesTheValidOnes`, `aMixedVoidBatchReportsEveryItem`, `aLockedItemIsReportedWhileTheOthersSucceed` | Ported as observed codes: the code comes from `ErrorCode` (`BulkInflightCode.failure`), not from the message (D-3) |
| `TestBulkInflightUpdate_InputValidation` | `BulkInflightServiceIT.anEmptyOrOversizedRequestIsRefusedAndActsOnNothing` | Ported (also 101 items, BK-7) |
| `TestBulkVoidInflight_RejectsEmptyList`, `_RejectsOversizedList`, `_RejectsMalformedJSON`, `TestBulkCommitInflight_RejectsEmptyList`, `_RejectsOversizedList` | `BulkInflightTransactionsIT.emptyOversizedAndMalformedRequestsAre400` | Ported |
| `queueBulkInflight` (QUEUED, ALREADY_QUEUED) | `BulkInflightServiceIT.queuedModeQueuesEachItemAndReportsTheAlreadyQueuedOnes`, `BulkInflightTransactionsIT.aQueuedVoidBatchReportsQueuedAndAlreadyQueued` | Ported |
| `TestInflightCommit_QueuedBulkBatchParent` | `BulkInflightTransactionsIT.aQueuedCommitOfABulkBatchIdIsAccepted`, `BulkInflightServiceIT.aBulkBatchIdVoidsEveryInflightLegOnTheQueuedPath` | Ported (IF-10) |
| `InflightWorker` amount on a parent (`transaction_inflight.go`) | `BulkInflightServiceIT.anAmountWithABulkBatchIdIsCommittedOnEveryLeg` | Ported: the one amount is committed on every leg; a leg that cannot take it is skipped (ticket 20's multi-leg rule) where Jblink answers an error after committing the others |
| (new) bulk-parent commit and void with skip_queue | `BulkInflightServiceIT.aBulkBatchIdCommitsEveryInflightLeg`, `BulkInflightTransactionsIT.aBulkBatchIdIsCommittedAndThenHasNothingLeftToVoid`, `aBulkBatchIdIsVoided` | New (IF-10) |
| (new) Money bounds per item, dry run or not | `BulkInflightTransactionsIT.aBadAmountRefusesTheWholeRequestDryRunOrNot` | New |
| (new) tenant scoping | `BulkInflightServiceIT.anotherTenantsHoldIsNotFound` | New (07 §2) |
| (new) expiry timer racing a bulk void or commit | `BulkInflightServiceIT.anExpiryTimerRacingABulkVoidAppliesOnce`, `anExpiryTimerRacingABulkCommitAppliesOnce` | New (ticket 21 x 24) |
| (new) pool of 4-16 workers capped by the JDBC pool | `BulkInflightPropertiesTest` | New (04 §9) |

## `transaction_dryrun_test.go`, `api/transaction_dryrun*_test.go` (ticket 25)

| Go scenario | Java test | Status |
|---|---|---|
| `TestPreviewTransactionProjectsWithoutWriting`, `TestDryRunTransactionReturns200AndWritesNothing` | `DryRunIT.aSyncDebitDryRunProjectsBalancesAndWritesNothing`, `DryRunServiceIT.aSyncTransferIsProjectedAndNothingIsWritten` | Ported; row, outbox, version and Redis footprint asserted |
| `TestDryRunTransactionDoesNotConsumeReference` | `DryRunIT.aSyncDebitDryRunProjectsBalancesAndWritesNothing` (real post after the preview is 201) | Ported |
| `TestPreviewTransactionDoesNotMutateCallerTransaction`, `TestNormalizePreviewStatus`, `TestPreviewTransactionRequiresTransaction` | Records are immutable; `PreviewMapperTest` (status rules) | Not applicable (no mutable model) |
| `TestPreviewTransactionRejectsInsufficientFunds`, `TestDryRunTransactionProjectsRejection`, `TestDryRunRejectedPreviewReportsNoStatus`, `TestDryRunAcceptedPreviewStillReportsStatus` | `DryRunIT.aFailingOverdraftIsAProjectedRejection`, `PreviewMapperTest` | Ported |
| `TestPreviewTransactionZeroAmountIsRejected` | `DryRunServiceIT.amountAndReferenceFailuresAreRejections` | Ported (`TXN_INVALID_AMOUNT`) |
| `TestPreviewTransactionAvailabilityHonoursInflight`, `TestAvailableBalanceMatchesEnforcement` | `DryRunServiceIT.aSyncTransferIsProjectedAndNothingIsWritten`, `PreviewBalancesTest.theFundsCheckSeesQueuedDebitsOnlyWhenAsked` | Ported; available also subtracts the path's queued debit (D-14) |
| `TestPreviewTransactionVirtualIndicatorIsNotCreated` | `DryRunIT.aMissingIndicatorIsProjectedVirtualAndNotCreated`, `DryRunServiceIT.indicatorsAreVirtualUntilTheyExist` | Ported |
| `TestPreviewTransactionRejectsReferenceInUse` | `DryRunIT.currencyPrecisionAndReferenceFailuresAreRejections`, `DryRunServiceIT.amountAndReferenceFailuresAreRejections` | Ported with D-13: a same-request reference is a replay note, a different one `TXN_IDEMPOTENCY_MISMATCH` |
| `TestPreviewTransactionNotesCurrencyMismatch` | `DryRunIT.currencyPrecisionAndReferenceFailuresAreRejections` | Changed by D-1: a mismatch is a `TXN_VALIDATION_ERROR` rejection, not a note |
| `TestDryRunTransactionOverridesSkipQueue` | `DryRunIT.aQueuedDebitDryRunStoresAndEnqueuesNothing` | Ported |
| `TestDryRunAndRealAgreeOnMissingBalance`, `TestDryRunAndRealAgreeOnValidationFailure` | `DryRunIT.requestAndLookupFailuresAgreeWithTheRealCall` | Ported |
| `TestRefundWithoutBodyStillWorks` | `RefundsIT.aRefundWithoutABodyIsQueued` | Ported |
| `TestDryRunInflightCommitProjectsSettlement`, `TestDryRunInflightWritesNothing`, `TestDryRunInflightReportsStatusAndAmount` | `DryRunIT.anInflightDryRunSettlesNothing`, `DryRunServiceIT.inflightActionsAreProjectedAsTheRealSettlement` | Ported (the ticket 24 bug: it used to settle for real) |
| `TestDryRunInflightVoidIgnoresAmount`, `TestDryRunInflightRejectsOverLimitAmount`, `TestDryRunInflightRejectsUnknownStatus` | `DryRunIT.inflightDryRunsProjectRejectionsAsTheRealPath` | Ported |
| `TestDryRunBulkCumulativeCatchesIntraBatchShortfall`, `TestDryRunBulkIndependentWhenQueued`, `TestDryRunBulkWritesNothing`, `TestDryRunBulkAtomicNotesCompensation` | `DryRunIT.aCumulativeBulkDryRunCatchesAnIntraBatchShortfall`, `DryRunServiceIT.bulkBatchesAreProjectedInOrder` | Ported; a cumulative projection stops at the first failing item, as the real batch does |
| `TestDryRunBulkInflightWritesNothing`, `TestDryRunBulkInflightReportsRepeatedID` | `DryRunIT.aBulkInflightDryRunSettlesNothing`, `DryRunServiceIT.bulkInflightItemsAreProjectedIndependently` | Ported |
| (new) sync projection honours the queued-debit guard (ticket 16, D-14) | `DryRunIT.theSyncProjectionSubtractsQueuedDebits`, `DryRunServiceIT.theSyncProjectionHonoursTheQueuedDebitGuard` | New |
| (new) split legs sum to the total; sync split stops at a failing leg; queued legs independent | `DryRunIT.aSplitDryRunListsEveryLegAndWritesNothing`, `aSyncSplitStopsAtTheFirstFailingLeg`, `DryRunServiceIT.syncSplitsAreProjectedLegByLeg`, `queuedSplitsAreProjectedLegsIndependently` | New (SP-1) |
| (new) preview contract shape | `DryRunIT.thePreviewShapeIsStable` | New (API-4) |
| (new) an item-level `dry_run` on a real batch is refused, never ignored | `DryRunIT.anItemLevelDryRunOnARealBatchIsRefused` | New (audit) |
| (new) the footprint detects real writes | `DryRunIT.theFootprintSeesRealWrites` | New |

## `internal/search/*_test.go`, `index_task_test.go`, `index_batch_ordering_test.go`, `api/search_api_test.go` (ticket 33)

> **Removed by jledger ticket 04 (D-104.1).** Search is gone and these tests were deleted; `SearchAndAccountsRemovedIT` checks that the routes answer 404 `GEN_NOT_FOUND` and that no `INDEX` events are written.

| Go scenario | Java test | Status |
|---|---|---|
| `TestIsMemoryBackpressure` (all cases) | `TypesenseExceptionTest` | Ported; a 503 is backpressure too (08 §4) |
| `TestTransactionSchemaHasEffectiveDate`, `TestTransactionSchemaHasQueuedParentTransaction`, `TestTransactionSchemaDefaultSortField`, `TestTransactionSchemaTimeFieldsComplete`, `TestAllSchemas`, `TestCollectionConfigsInitialized` | `SearchSchemasTest` | Ported, plus the `tenant_id` facet and `<bigint>_sort` companions |
| `TestSchemaMigrationFields` | `SearchSchemasTest.migrationAddsMissingFieldsAndRetypesInt64BigIntegers` | Ported; the retired `rate`/`sources`/`destinations` cases are not applicable (no legacy collections) |
| `TestRequiredLegacyArrayFields`, `TestApplyLegacyArrayFields` | Not applicable: no pre-existing Jblink collections to stay compatible with | — |
| `TestTypesenseClient_ConvertNumberField_*`, `_NormalizeTimeFields_*`, `_ProcessMetadata_*`, `TestGetDefaultValue`, `TestToMap_*` | `SearchDocumentsTest` | Ported: documents are built from typed models, so the string/float coercions become direct conversions |
| `TestIndexBatch_*` (dependencies, dedup) | `SearchIndexerTest.testProcessIndexBatch_PrimaryTransactionRereadsPostgres`, `balancesOfTheWholeBatchAreImportedBeforeAnyTransaction` | Ported |
| `TestProcessIndexRefresh_LedgerUsesLatestDatabaseStateRegardlessOfTaskOrder`, `TestProcessIndexRefresh_BalanceUsesWorkerTimeRead`, `TestProcessIndexBatch_RefreshBeforePrimaryRead` | `SearchIndexerTest.testProcessIndexRefresh_LedgerUsesLatestDatabaseStateRegardlessOfTaskOrder`, `IndexWorkerIT.aQueuedRefreshAbsorbsLaterRefreshesOfTheSameDocumentUntilItRuns`, `SearchIT.aMetadataUpdateRefreshesTheDocument` | Ported: every task re-reads Postgres, so no snapshot can overwrite a newer stamp |
| `TestProcessIndexRefresh_TransactionScopeHydratesFlags` | `SearchIT.aMetadataUpdateRefreshesTheDocument` (the transaction source re-reads the row and its `parent_transaction` children) | Ported |
| `TestProcessIndexBatch_FetchErrorDoesNotUpsertStalePrimary`, `TestProcessIndexBatch_UnknownCollectionKeepsSnapshot` | `SearchIndexerTest.aDocumentThatIsGoneIsSkippedAndTheTaskCompletes`, `aCollectionWithNoSourceYetCompletesWithoutIndexing` | Changed: tasks carry no snapshot, so a collection without a source (identities, reconciliations) completes |
| `TestProcessIndexTask_LegacySnapshotPathUnchanged`, `TestProcessIndexBatch_CustomIndexQueuePrefixStillRereadsTransaction` | Not applicable: no snapshot tasks, no custom index-queue prefix | — |
| `TestCreateCollection_ServerErrorIsNotSwallowed`, `TestHandleNotification_UpsertServerErrorPropagates`, `TestHandleBatchNotification_FailingDependencyStopsBatch` | `SearchIndexerTest.anOrdinaryTypesenseErrorFailsTheTasksOfThatCollection`, `aRejectedDocumentFailsOnlyTheTasksThatNeedIt`, `IndexWorkerIT.otherFailuresAreRetriedUpToTheAttemptLimitThenDropped` | Ported |
| (new) backpressure retried every interval without counting an attempt | `IndexWorkerIT.backpressureIsRetriedEveryIntervalWithoutCountingAnAttempt`, `anOutOfMemoryAnswerIsBackpressureToo`, `SearchIndexerTest.aServiceUnavailableAnswerIsBackpressure` | New (08 §4, 09 §2) |
| `TestSearchValidation`, `TestMultiSearchValidation` | `SearchIT.invalidSearchesAre400SrchQueryInvalid` | Changed: an unreachable Typesense is `SRCH_FAILED` (06 §3), not 400 |
| `TestSearchWithTypesense` (search 201, multi-search 200) | `SearchIT.theSearchContractMatchesJblink` (request bodies in `fixtures/jblink/search/`) | Ported; documents are indexed through the outbox instead of a reindex |
| (new) cross-tenant leak: hostile `filter_by`, `$` joins, `preset`, API-key parameters (10 §5 phase 7) | `SearchIT.tenantBNeverSeesTenantADocuments`, `TypesenseScopedSearchIT.theScopedKeyAloneConfinesASearchToItsTenant`, `TenantFilterTest`, `TypesenseSearchServiceTest`, `SearchSchemasTest.noSharedCollectionReferencesAnother` | New (07 §3) |
| (new) outbox to Typesense, sync and queued | `SearchIT.aCommittedTransactionBecomesSearchable`, `aQueuedTransactionAndItsQueueCopyAreIndexed`, `aBalanceNamingAnIdentityIsIndexed`, `identitiesAreIndexedUpdatedAndRemoved` | New (D-2) |
| (new) search disabled | `SearchDisabledIT`, `IndexWorkerIT.withSearchDisabledTheDispatcherDoesNothing` | New (08 §4) |
| (new) search needs the collection's own read scope too (identity PII) | `SearchIT.searchNeedsSearchReadAndTheCollectionsOwnReadScope` | New (07 §5) |
| (new) curated hits: `pinned_hits`, `hidden_hits`, `enable_overrides` refused; `filter_curated_hits=true` forced and embedded in the scoped key | `TypesenseSearchServiceTest.curationParametersAreRefusedAndCuratedHitsAreAlwaysFiltered`, `TypesenseScopedSearchIT`, `SearchIT.tenantBNeverSeesTenantADocuments` | New (07 §3) |
| `TestReindexProgressLifecycle` | `SearchReindexIT.progressIsNotFoundBeforeTheFirstStartAndAvailableAfter`, `SearchReindexControllerTest` (202/404/200), `SearchReindexerIT.noProgressBeforeTheFirstReindex` | Ported (ticket 34) |
| `TestReindexConflictWithTypesense` | `SearchReindexIT.twoConcurrentStartsGiveOne202AndOne409`, `SearchReindexerIT.twoConcurrentStartsStartOneJobAndTheOtherSeesItsProgress`, `SearchReindexControllerTest.aStartWhileOneRunsIs409WithTheRunningProgress` | Ported; the conflict is per scope (tenant, or all tenants), claimed atomically in Redis |
| `TestNewReindexService_ClampsBatchSize` | `SearchReindexerIT.aMissingBatchSizeMeansOneThousand`, `SearchReindexControllerTest.noBodyOrNoBatchSizeUsesTheDefault` | Ported |
| `TestGetProgress_ReturnsCopy` | Not applicable: progress is a JSON value in Redis, read fresh each time | — |
| `TestStartReindex_HappyPath` | `SearchReindexerIT.aTenantReindexUpsertsEveryCollectionInOrderAndCompletes`, `SearchReindexIT.droppedCollectionsAreRefilledWithIdenticalContent` (10 §4 E2E) | Changed: collections are never dropped (they are shared by tenants); the job ensures they exist and upserts |
| `TestStartReindex_DataSourceFailureMarksFailed`, `TestStartReindex_TypesenseDownFails`, `TestStartReindex_FallbackAbortsWhenTypesenseIsDown` | `SearchReindexerIT.anUnreachableTypesenseFailsTheJob` | Ported |
| `TestStartReindex_RejectedDocumentIsRecordedNotFatal` | `SearchReindexerIT.aRefusedDocumentIsRecordedWithoutFailingTheJob` | Ported |
| `TestRetryWithMemoryBackpressurePausesAndResumes`, `TestStartReindex_PausesOnOutOfMemoryThenResumes` | `SearchReindexerIT.memoryBackpressurePausesTheJobUntilTypesenseRecovers` | Ported |
| `TestRetryWithMemoryBackpressureRespectsContextCancellation` | `SearchReindexerIT.aJobPastItsTimeoutStopsAsFailed` | Changed: the bound is the 30 min job timeout (08 §4) |
| `TestStartReindex_IndexesPagesInChunks` | `SearchReindexerIT.aTenantReindexUpsertsEveryCollectionInOrderAndCompletes` (batch 2) | Ported |
| `TestStartReindex_BulkFailureFallsBackToSingleDocuments` | Not ported: an import answers per document, so refused documents are recorded individually without a fallback | — |
| `TestShouldReindex`, `TestTryReindexIfNeeded_NilArgsAreSafe` | `SearchReindexIT.anEmptyTypesenseIsFilledAtStartUp` | Ported; runs on the leader that migrated the schema |
| (new) tenant isolation of progress and documents (07 §3) | `SearchReindexIT.aTenantsReindexTouchesNeitherAnotherTenantsDocumentsNorProgress`, `SearchReindexerIT.oneTenantsReindexNeitherBlocksNorShowsInAnothersProgress` | New |
| (new) platform admin all-tenants reindex (08 §4) | `SearchReindexIT.thePlatformAdminReindexesEveryTenant`, `SearchReindexerIT.anAllTenantsReindexReadsEveryTenantUnderItsOwnContext`, `SearchReindexControllerTest.thePlatformAdminStartsAndWatchesTheAllTenantsReindex` | New |
| (new) `reindex` CLI (09 §5) | `SearchReindexIT.theReindexCommandRefillsATenantAndFailsForAnUnknownOne`, `ReindexCommandTest` | New |
| (new) reindex while search is disabled: 503 `SRCH_FAILED` | `SearchReindexControllerTest.bothEndpointsAre503WhileSearchIsDisabled`, `SearchDisabledIT.reindexEndpointsAnswer503SrchFailed` | New (08 §4) |

## `reconciliation_rules_test.go`, `api/reconciliation_api_test.go` upload and rule cases (ticket 35)

| Go scenario | Java test | Status |
|---|---|---|
| `TestRecon_ValidateRuleBasics` | `MatchingRuleValidatorTest.anEmptyNameIsRefused`, `noCriteriaIsRefused`, `aValidRuleIsAccepted` | Ported |
| `TestRecon_ValidateOperator`, `TestRecon_ValidateField` | `MatchingRuleValidatorTest.unknownOperatorsAreRefused`, `unknownFieldsAreRefused` | Ported |
| `TestRecon_ValidateDrift` | `MatchingRuleValidatorTest.driftIsCheckedForTheFieldAndOperator` | Ported; `contains` drift is now a 0–100 similarity percentage (ticket 35), so "amount contains drift 1000 unchecked" is refused |
| `TestRecon_ValidateCriteria`, `TestRecon_ValidateRule` | `MatchingRuleValidatorTest.aCriterionNeedsFieldAndOperator`, `everyFieldAndOperatorCombinationIsAcceptedWithoutDrift`, `anInvalidSecondCriterionFailsTheRule` | Ported |
| `TestRecon_CreateMatchingRule`, `TestCreateMatchingRule` (Invalid JSON) | `MatchingRulesIT.createReturns201WithTheRuleAsStored`, `anInvalidRuleIs400RuleInvalidAndAMalformedBodyIs400` | Ported (`RECON_RULE_INVALID`) |
| `TestRecon_UpdateMatchingRule`, `TestUpdateMatchingRule` | `MatchingRulesIT.updateReplacesTheRuleKeepsCreatedAtAndAdvancesUpdatedAt`, `updatingAnUnknownRuleIs404` | Ported (`RECON_RULE_NOT_FOUND`) |
| `TestRecon_DeleteMatchingRule`, `TestDeleteMatchingRule` | `MatchingRulesIT.deleteAnswersTheJblinkMessageAndASecondDeleteIs404` | Ported |
| `TestRecon_GetMatchingRule`, `TestRecon_ListMatchingRules`, `TestRecon_GetMatchingRulesByIDs` | `MatchingRuleService.get` (used by ticket 36) | Pending (ticket 36; no GET endpoint in 05 §11) |
| `TestUploadExternalData` (Valid CSV / Valid JSON / Missing file part) | `ReconciliationUploadIT.aCsvFileIsStoredRowByRowUnderANewUploadId`, `aJsonFileIsStored`, `neitherFileNorUrlIs400` | Ported |
| `TestUploadExternalData` (CSV missing required columns) | `ReconciliationUploadIT.aFileMissingAColumnOrWithABadRowIs400AndStoresNothing`, `StatementParserTest` | Changed by ticket 35: 400 `RECON_UPLOAD_FAILED` (Jblink: 500), and a bad row fails the whole upload |
| `TestUploadExternalData_RejectsOversizedBody` | `ReconciliationUploadIT.aFileOverTheUploadLimitIs413` | Ported |
| `TestUploadExternalData_URLDownload` (valid CSV / invalid scheme / server error / file wins / JSON body) | `ReconciliationUploadIT.aUrlFormFieldIsFetchedAndStored`, `aMalformedUrlIs400UrlInvalid`, `aFailingOrSlowServerIs500ProcessingFailed`, `aFileWinsOverAUrl`, `aJsonOrUrlEncodedBodyWithAUrlIsFetchedAndStored` | Ported |
| `TestUploadExternalData_URLWhitelist` (host not in whitelist / empty whitelist / timeout) | `ReconciliationUploadIT.aHostOutsideTheWhitelistIsRefusedAlsoAfterARedirect`, `UploadUrlGuardTest.anEmptyWhitelistDeniesEverything`, `StatementDownloaderTest.aSlowBodyIsCutOffAtTheTimeout` | Ported |
| `TestUploadExternalData_URLWhitelist` (oversize download returns 500) | `StatementDownloaderTest.aBodyOverTheLimitIsPayloadTooLarge` | Changed: 413 `GEN_PAYLOAD_TOO_LARGE` |
| (new) SSRF: names resolving to 127.0.0.1 / 10.x / 169.254.x, IPv6 and mapped forms; redirect to a private address | `UploadUrlGuardTest`, `StatementDownloaderTest.aWhitelistedHostRedirectingToAPrivateAddressIsRefused` | New (07 §10, 10 §4) |
| (new) 1000+ row file, batches of 1000, all-or-nothing | `ReconciliationUploadIT.aLargeFileIsStoredInFullAcrossSeveralBatches`, `ReconciliationSchemaIT.anUploadsRowsAreStoredInBatchesAndSeenOnlyByItsTenant` | New (08 §5.1) |
| (new) scopes and tenancy | `ReconciliationUploadIT.uploadNeedsReconciliationWriteAndStaysInTheCallersTenant`, `MatchingRulesIT.ruleChangesNeedTheReconciliationScope`, `anotherTenantsRuleIsNotFound` | New (07 §5) |
| Tenant isolation (RLS) | `ReconciliationSchemaIT` (all six reconciliation tables) | Covered (10 §6) |
| (new) DNS rebinding: the connection is pinned to the guard-approved address, Host header kept | `StatementDownloaderTest.theConnectionIsPinnedToTheApprovedAddressAndKeepsTheHostHeader`, `aChunkedBodyIsReadInFull` | New (07 §10) |
| (new) special-purpose IPv4 (192.0.0/24, 198.18/15, 240/4); IPv6 deny-by-default (2000::/3 minus 2001::/23, 2001:db8::/32, 2002::/16, 3fff::/20); IPv4 inside mapped and NAT64 addresses | `AddressPolicyTest` | New (07 §10) |
| (new) one deadline over connect, head and body; at most 5 interim responses and 16 KiB of head | `PinnedHttpClientTest` | New (07 §10) |
| (new) CSV field (64 KiB) and fields-per-record (1024) caps; JSON string cap | `StatementParserTest.anOversizedFieldIsRefused`, `aRecordWithTooManyFieldsIsRefused`, `anOversizedJsonStringIsRefused` | New |

## `reconciliation_test.go`, `reconciliation_matching_test.go`, `reconciliation_engine_test.go`, `api/reconciliation_api_test.go` run cases (ticket 36)

| Go scenario | Java test | Status |
|---|---|---|
| `TestMatchingRules` (amount/date drift, partial description and reference, currency, multiple criteria, non-matching) | `ReconciliationMatcherTest.amountMatchingWithDrift`, `dateMatchingWithDrift`, `descriptionAndReferencePartialMatching`, `currencyExactMatching`, `multipleCriteriaMatching`, `nonMatchingRule` | Ported |
| `TestRecon_MatchesGroupAmount_*`, `TestRecon_AmountDriftFractionSemantics`, `TestRecon_NegativeAmountsMatchWithinDrift` | `ReconciliationMatcherTest.amountEqualsBoundaries`, `amountGreaterAndLessThanAreStrictAndContainsNeverMatches` | Changed: drift scales the **external** amount (`|ext − int| ≤ drift × |ext|`, ticket 36), so the boundary rows are restated against the external side |
| `TestRecon_MatchesGroupDate_*`, `TestRecon_DateDriftComparesFractionalSeconds`, `TestRecon_DateOperatorsAlignedWithValidation` | `ReconciliationMatcherTest.dateEqualsBoundaries`, `dateGreaterAndLessThanCompareTheExternalDateStrictly` | Ported (`after`/`before` are not valid operators here; `greater_than`/`less_than` are) |
| `TestRecon_MatchesString_*`, `TestRecon_MatchesCurrency`, `TestRecon_DominantCurrency` | `ReconciliationMatcherTest.stringEqualsIsCaseInsensitiveAndMatchesAnyGroupPart`, `containsUsesContainmentThenLevenshteinSimilarity`, `currencyIsCaseInsensitiveAndAMixedGroupPasses` | Ported (Levenshtein over code points, not bytes) |
| (new) `contains` on 64 KB statement fields stays bounded (first 255 code points, length-gap short cut, banded Levenshtein) | `ReconciliationMatcherTest.containsOnLargeFieldsStaysFast`, `levenshteinBandMatchesTheFullDistanceWithinTheBound` | New (review finding) |
| `TestRecon_MatchesRules_EdgeCases`, `TestRecon_MatchesGroup_SumAndEarliestDate` | `ReconciliationMatcherTest.ruleSetEdgeCases`, `aGroupSumsAmountsTakesTheEarliestDateAndJoinsTexts` | Ported |
| `TestRecon_CalculateMatchingBounds` | `ReconciliationMatcherTest.boundsWidenAcrossRulesAndAreDroppedWhenARuleHasNoSuchCriterion` | Changed: a bound is dropped when some rule lacks that criterion (Jblink would wrongly exclude that rule's matches) |
| `TestRecon_OneToOne_ExactMatchAndQueryBounds`, `TestRecon_OneToOne_DriftBoundary`, `TestReconciliationEdgeCases` (no internal match) | `ReconciliationRunIT.oneToOneMatchesWithinDriftOnceEachAndStampsMetadata`, `aDriftOfZeroNeedsTheExactAmountAndCurrencyMustAgree` | Ported |
| `TestOneToManyReconciliation`, `TestOneToManyReconciliationNoMatches`, `TestRecon_OneToManyReportsUnmatchedWhenNoGroupsExist`, `TestRecon_MatchSingleTransaction_ConsumesGroupAndOrientsIDs` | `ReconciliationRunIT.oneToManyMatchesAGroupBySummedAmount`, `oneToManyWithNoMatchingGroupLeavesTheExternalUnmatched` | Ported (`meta_data.<key>` grouping is new) |
| `TestManyToOneReconciliationUsesUploadID`, `TestRecon_ProcessTransactions_UsesInternalSourceForManyToOne` | `ReconciliationRunIT.manyToOneMatchesAGroupOfExternalsToOneInternal` | Changed: external **groups** are the unit (08 §5.3), so misses are external ids |
| `TestRecon_Process_DryRunSkipsPersistence`, `TestRecon_StartReconciliation_DryRunCompletes`, `TestRecon_FinalizeReconciliation_DryRun` | `ReconciliationRunIT.aDryRunCountsButLeavesTransactionMetadataUntouched` | Changed: a dry run still records matches and misses (counts, resume); only the metadata stamp is skipped |
| `TestRecon_Process_RecordsMatchesUnmatchedAndMetadata`, `TestRecon_FinalizeReconciliation_NonDryRun` | `ReconciliationRunIT.oneToOneMatchesWithinDriftOnceEachAndStampsMetadata` | Ported |
| `TestRecon_Process_SavesProgressAtInterval`, `TestRecon_LoadReconciliationProgress`, `TestRecon_InitializeReconciliationProgress` | `ReconciliationRunIT.aRunKilledMidWayResumesFromItsCheckpointWithoutDoubleCounting` | Ported; the checkpoint commits with its step, so a kill mid-step redoes only that step |
| `TestRecon_StartReconciliation_ProcessFailureMarksFailed`, `TestRecon_ProcessReconciliation_TransactionFetchError` | `ReconciliationRunIT.aRunWhoseStepKeepsFailingIsMarkedFailedAfterTheRetries` | Ported (after `max-retries`) |
| `TestRecon_ProcessReconciliation_RuleFetchError`, `TestStartReconciliation` (missing rules / unknown rule) | `ReconciliationRunIT.startValidatesItsRequest` | Changed: rules are loaded (and snapshotted) at start, so an unknown rule is 404 `RECON_RULE_NOT_FOUND` at once |
| `TestInstantReconciliation` (empty list, missing rules), `TestRecon_StartInstantReconciliation_*` | `ReconciliationRunIT.startInstantValidatesItsRequestAndDefaultsTheStrategy`, `ReconciliationWorkerIT.anInstantRunIsReconciledAsynchronously` | Ported; an omitted strategy is `default-strategy` |
| `TestGetReconciliation` | `ReconciliationRunIT.getIsTenantScoped` | Ported (`RECON_NOT_FOUND`, also for another tenant's id) |
| `TestRecon_ProcessTransactionInBatches`-style worker run (10 §4 reconciliation-run E2E) | `ReconciliationWorkerIT.anUploadedStatementIsReconciledAsynchronously` | Ported as a full-stack Testcontainers IT (no compose E2E harness exists) |
| `TestRecon_CreateReconciler_Dispatch`, `TestRecon_CreateTransactionProcessor`, `TestRecon_GetResults`, `TestRecon_Process_Record*ErrorPropagates`, `TestRecon_ProgressSaveErrorIsNonFatal` | — | Not applicable: mock-level internals; each step is one transaction, so any write error fails (and retries) the step |

## `webhooks_test.go`, `webhooks_process_test.go`, metadata webhook cases (ticket 26)

| Go scenario | Java test | Status |
|---|---|---|
| `TestSendWebhook`, `TestProcessWebhook_DeliversSignedPayload` | `WebhookSenderTest.aDeliveryIsSignedAndCarriesTheTenantsHeaders`, `WebhookDeliveryIT.aQueuedLifecycleIsDeliveredSignedWithTheTenantsSecret` | Ported; secret, URL and headers are per tenant (07 §3, D-11) |
| signature vector (`webhooks.go:76-129`) | `WebhookSignerTest.theSignatureMatchesAKnownVector`, `anyChangeToTheBodyTimestampOrSecretChangesTheSignature`, `verifyAcceptsOnlyTheMatchingSignature` | Ported (07 §9) |
| `TestProcessWebhook_NoSignatureHeadersWithEmptySecret` | `WebhookSenderTest.withoutASecretTheDeliveryIsUnsigned` | Ported (a tenant without `webhook_secret`) |
| `TestProcessWebhook_NoURLConfiguredIsNoOp`, `TestSendWebhook_NoURLConfiguredSkipsEnqueue` | `WebhookDeliveryIT.aTenantWithoutAWebhookUrlCompletesItsEventsWithoutAnyCall` | Ported; the outbox row completes, no call, no failure counted |
| `TestProcessWebhook_Non2xxTriggersRetry`, `TestProcessWebhook_ConnectionRefusedReturnsError` | `WebhookSenderTest.aNon2xxAnswerIsReturned`, `aRefusedConnectionThrows`, `WebhookDeliveryIT.aFailedDeliveryIsRetriedWithTheSameBodyUntilItSucceeds` | Ported; backoff 1 s doubling to 1 h, same body on every attempt |
| `TestProcessWebhook_MalformedTaskPayloadReturnsError` | `WebhookWorker` dead-letters a malformed entry (`outcome=malformed`) | Ported (no dedicated test) |
| `TestConnectionReuse`, `TestHTTPClientConfiguration`, `TestProcessWebhookWithReusedClient` | `WebhookSenderTest.aSlowAnswerTimesOut` | Ported as the timeout check; one `RestClient` per process |
| `TestSendWebhook_EnqueuesTaskWithPayloadOnConfiguredQueue` | `OutboxRedisOutageIT.aWebhookCommittedDuringTheOutageReachesTheDeliveryQueueAfterIt` | Ported; `ledger:q:webhook` via the outbox |
| `TestSendWebhook_UnmarshalablePayloadReturnsError` | n/a | Not applicable (bodies are rendered from service models) |
| `TestMetadataUpdatedEventName`, `*EmitsWebhook*` (metadata) | `WebhookEventsTest.metadataEventsAreNamedAfterTheEntity`, `WebhookOutboxIT.aMetadataUpdateWritesEntityMetadataUpdated` | Ported (`event_id` per update) |
| `getEventFromStatus` | `WebhookEventsTest.eachTransactionStatusHasItsEvent`, `aMissingStatusFallsBackToUnknown` | Ported |
| (new) the event commits with its change, none on rollback (D-2) | `WebhookOutboxIT.*` | New |
| (new) dead-letter after the last attempt, `ledger.webhook.failed`, logs without secrets | `WebhookDeliveryIT.aDeliveryThatKeepsFailingIsDeadLetteredAfterTheLastAttempt` | New (08 §1, 09 §2) |
| (new) tenant isolation of deliveries | `WebhookDeliveryIT.eachTenantsEventsGoOnlyToItsOwnUrlWithItsOwnHeadersAndSecret`, `TenantServiceIT.theWebhookTargetCarriesTheDecryptedSecretOfThatTenantOnly` | New (07 §3) |

## `balance_monitor_*_test.go`, `api/balance_monitor_*_test.go`, `database/balance_monitor_*_test.go` (ticket 28)

| Go scenario | Java test | Status |
|---|---|---|
| `CheckCondition` (every operator and field), `TestCheckCondition_EqualityOperator_RealDB`, `TestBalanceMonitorEdge_EveryOperator`, `_EveryConditionField` | `MonitorConditionsTest.everyOperatorComparesTheFieldWithThePreciseValue`, `comparisonsAreExactOnHugeIntegers` | Ported; exact `BigInteger` comparison (08 §3) |
| `MonitorPreciseValue`, `TestCreateMonitor_FractionalThreshold_RealDB`, `TestBalanceMonitor_FractionalThresholdBoundary` | `MonitorConditionsTest.thePreciseValueRoundsHalfUp`, `BalanceMonitorServiceIT.aFractionalThresholdIsRoundedHalfUpNotTruncated` | Ported; half-up (AM-8), so 0.29 x 100 is 29, where Jblink's float truncation gives 28 |
| `NormalizeTrigger`, `TestCreateBalanceMonitor_Trigger`, `TestUpdateBalanceMonitor_Trigger`, `TestCreateMonitor_DefaultsToEdge_RealDB`, `_KeepsAnExplicitTrigger_RealDB` | `MonitorConditionsTest.aMissingTriggerIsEdge`, `anyOtherTriggerIsRefused`, `BalanceMonitorServiceIT.aMonitorIsStoredWithAMonIdAPreciseValueAndTheEdgeDefault`, `anUnknownTriggerFieldOrOperatorIsAValidationError`, `BalanceMonitorApiIT.invalidMonitorsAre400WithTheLegacyErrorsKey` | Ported |
| `TestGetMonitor_OmitsConditionStateForLevel_RealDB`, `TestBalanceMonitor_GetEndpointsReportTriggerAndState` | `BalanceMonitorServiceIT.aLevelMonitorReportsNoConditionState`, `BalanceMonitorApiIT.aLevelMonitorHasNoConditionState` | Ported |
| `TestUpdateMonitor_PreservesCallbackURL_RealDB`, call_back_url never serialized | `BalanceMonitorIsolationIT.anUpdateReArmsTheEdgeStateOnlyWhenWhatItWatchesChanges`, `BalanceMonitorApiIT.aMonitorIsCreatedWithItsPreciseValueAndNeverShowsItsCallbackUrl` | Ported (01 §3.5) |
| `TestUpdateMonitor_RearmsState_RealDB`, `_KeepsStateAndTriggerWhenOnlyTheDescriptionChanges_RealDB` | `BalanceMonitorIsolationIT.anUpdateReArmsTheEdgeStateOnlyWhenWhatItWatchesChanges` | Ported |
| `TestUpdateMonitor_*` / `TestBalanceMonitor_*OnPut*` (omitted, null and empty description; omitted field, operator, balance; precision without value; value and precision; explicit zero; SDK rename zero; unknown operator) | `BalanceMonitorServiceIT.anOmittedDescriptionIsKeptAndAnEmptyOneClearsIt`, `omittedFieldsKeepTheStoredOnes`, `aPrecisionWithoutAValueKeepsTheStoredLineAndSaysSo`, `aValueAndPrecisionRescaleTheLine`, `anExplicitZeroMovesTheLineButTheSdkRenameShapeDoesNot`, `anUpdateWithAnUnknownOperatorOrTriggerIsAValidationError`, `BalanceMonitorApiIT.putIsAPartialUpdate` | Ported (`null` counts as absent) |
| `TestUpdateMonitor_InvalidatesBothBalancesWhenMoved`, `_InvalidatesOnceWhenTheBalanceIsUnchanged`, `TestMonitorCache_RoundTripsTheTrigger` | `BalanceMonitorServiceIT.theCacheIsEvictedOnCreateUpdateAndDeleteForEveryBalanceConcerned` | Ported; eviction after commit, key `ledger:{tenant}:monitors:{balanceId}` (ruling 9) |
| `TestBalanceMonitor_MovedMonitorFollowsItsBalance`, `_MovedLevelMonitorStopsAlertingOnTheOldBalance`, `TestTransitionMonitorState_IgnoresAnotherBalance_RealDB` | `BalanceMonitorServiceIT.aMovedMonitorFollowsItsNewBalance`, `BalanceMonitorIsolationIT.theCasRecordsAVersionOnlyOnceAndNeverGoesBack` | Ported |
| `TestCheckBalanceMonitors_LevelFiresEveryTime`, `TestBalanceMonitorLevel_EndToEnd` | `BalanceMonitorServiceIT.aLevelMonitorFiresOnEveryEvaluationWhileTheConditionHolds`, `BalanceMonitorApiIT.anEdgeMonitorFiresOneSignedBalanceMonitorWebhookWithTheSnapshot` | Ported |
| `TestCheckBalanceMonitors_EdgeFiresOnceOnCrossing`, `_EdgeRearmsAndFiresAgain`, `TestBalanceMonitor_AlertCountMatchesTheLedgerWalk`, `_EdgeIsNeverNoisierThanLevel` | `BalanceMonitorServiceIT.anEdgeMonitorFiresOnceOnCrossingAndAgainOnlyAfterReArming`, `transfersAcrossTheLineFireAnEdgeMonitorOnce` | Ported (phase-4 exit: true→false→true fires twice) |
| `TestCheckBalanceMonitors_EdgeStaleEvaluationDoesNotFire`, `TestTransitionMonitorState_VersionFence_RealDB` | `BalanceMonitorServiceIT.anOlderBalanceVersionArrivingAfterANewerOneNeverFires`, `aStaleFalseEvaluationDoesNotReArmTheMonitor`, `BalanceMonitorIsolationIT.theCasRecordsAVersionOnlyOnceAndNeverGoesBack` | Ported (phase-4 exit CAS test) |
| `TestTransitionMonitorState_ConcurrentEvaluations_RealDB`, `TestBalanceMonitorEdge_ConcurrentTransactions` | `BalanceMonitorServiceIT.concurrentEvaluationsOfTheSameCrossingFireExactlyOnce`, `concurrentOutOfOrderEvaluationsOfOneTransitionFireExactlyOnce` | Ported (phase-4 exit CAS test) |
| `TestBalanceMonitorEdge_MixedTriggersOnOneBalance`, `_DuplicateMonitors`, `_ManyMonitorsOnOneBalance` | `BalanceMonitorServiceIT.eachMonitorOfABalanceKeepsItsOwnState` | Ported |
| `TestBalanceMonitorEdge_CreatedWhileConditionAlreadyHolds`, `TestBalanceMonitor_ZeroThresholdEndToEnd`, `_OverdraftThreshold` | `BalanceMonitorServiceIT.anEdgeMonitorCreatedWhileItsConditionHoldsFiresOnTheFirstWrite`, `BalanceMonitorApiIT.anEdgeMonitorFiresOneSignedBalanceMonitorWebhookWithTheSnapshot` | Ported |
| `TestBalanceMonitorEdge_DeleteWhileTriggered` | `BalanceMonitorServiceIT.aDeletedMonitorNeverFires` | Ported |
| `TestBalanceMonitorEdge_WebhookPayload`, `_EndToEnd` | `BalanceMonitorServiceIT.theAlertCarriesTheMonitorAndTheBalanceSnapshotButNoCallbackUrl`, `BalanceMonitorApiIT.anEdgeMonitorFiresOneSignedBalanceMonitorWebhookWithTheSnapshot` | Ported; the payload adds the triggering balance snapshot (08 §3) |
| `TestBalanceMonitorEdge_InflightCommit`, `_BulkBatch` | `BalanceMonitorServiceIT.anInflightHoldAndItsCommitEachWriteTheirOwnEvaluations`, `aSyncTransferWritesOneMonitorEvaluationPerBalanceAsOfThatWrite`, `QueuedCoalescingIT.aCoalescedBatchWritesOneMonitorEvaluationPerBalanceAsOfTheBatchWrite` | Ported; one `MONITOR_EVAL` row per balance write (sync, worker, coalesced batch, inflight commit/void) |
| `TestCheckBalanceMonitors_EdgeReleasesWhenTheWebhookCannotBeQueued`, `TestReleaseMonitorState*` | n/a | Not applicable: the CAS and the `balance.monitor` outbox row commit in one DB transaction (08 §3), so there is nothing to release |
| `TestCheckBalanceMonitors_EdgeTransitionErrorDoesNotFire`, `TestTransitionMonitorState_Error` | `MonitorEvalDispatcher` (a failure rolls back and the relay retries) | Ported (no dedicated test) |
| `TestCheckBalanceMonitors_UnsetTriggerIsLevel`, `TestMonitorCache_PreUpgradeEntryDecodesAsLevel`, `TestMonitorTriggerMigration_KeepsExistingMonitorsLevel_RealDB`, `TestBalanceMonitor_LegacyRow*`, `TestGetMonitors_ToleratesNullPrecision_RealDB` | n/a | Not applicable (no pre-trigger rows or cache entries; `trigger_type`, `precision` and `precise_value` are NOT NULL) |
| `TestGetMonitors_ToleratesNullCallbackAndDescription_RealDB`, `TestBalanceMonitor_NullCallbackDoesNotSilenceSiblings` | `BalanceMonitorServiceIT.monitorsAreListedForTheTenantAndPerBalance` | Ported (monitors without a callback) |
| `TestMonitorTriggerCheckConstraint_RealDB` | `V28.1` CHECK constraints | Ported (no dedicated test) |
| (new) RLS isolation of `balance_monitors` | `BalanceMonitorIsolationIT.*` | New (10 §6, 07 §2) |
| (new) a balance the tenant does not have is 404 `BAL_NOT_FOUND`; unknown monitor 404 `BAL_MONITOR_NOT_FOUND` | `BalanceMonitorServiceIT.aMonitorOnABalanceTheTenantDoesNotHaveIs404BalNotFound`, `anUnknownMonitorIs404BalMonitorNotFound`, `BalanceMonitorApiIT.*404*` | New (06 §3) |

## `identity_test.go`, `api/identity_test.go`, `api/identity_tokenization_api_test.go`, `internal/tokenization/tokenization_test.go` (ticket 29)

| Go scenario | Java test | Status |
|---|---|---|
| `TestNewTokenizationService`, `TestKeySize`, `TestInvalidKeySize` | `PiiTokenizerTest.onlyA32ByteKeyIsAccepted`, `LocalKeyProviderTest.aSecretThatIsNot32BytesIsRefusedWithoutEchoingIt` | Ported |
| `TestTokenizeDetokenize_StandardMode`, `TestUTF8Tokenization` | `PiiTokenizerTest.standardTokensRoundTrip`, `aStandardTokenIsBase64OfNonceCiphertextAndTag`, `theNonceIsRandomSoEqualValuesGiveDifferentTokens` | Ported |
| `TestTokenizeDetokenize_FormatPreservingMode`, `TestGenerateTokenWithFormat`, `TestUTF8FormatPreservation`, `TestGenerateTokenWithFormat_UTF8` | `PiiTokenizerTest.formatPreservingTokensMaskEveryLetterAndDigit` | Deliberate deviation (security review, kept by the user ruling of 2026-11-28: security over parity): every Unicode letter or digit is masked and the HMAC key is HKDF-derived, so visible parts differ from Jblink's; vectors from an independent Python implementation, plus `noLetterOrDigitOfTheValueSurvivesInTheVisiblePart` |
| `TestDetokenize_AutoDetection`, `TestDetokenizeWithMode`, `TestDetokenize_InvalidToken` | `PiiTokenizerTest.formatPreservingTokensMaskEveryLetterAndDigit`, `malformedTokensAreRefused`, `aTamperedTokenIsDetected`, `aTamperedCiphertextInsideAFormatPreservingTokenIsDetected` | Ported |
| `TestTokenizableFields` | `IdentitiesIT.tokenizeSingleFieldsThenDetokenizeThem` (`category` is refused) | Ported; names are snake_case, camelCase accepted |
| (new) tenant keys (07 §3), key providers | `PiiTokenizerTest.aTokenDoesNotOpenUnderAnotherKey`, `IdentityServiceIT.eachTenantGetsItsOwnWrappedDataKey`, `aTokenFromAnotherTenantDoesNotDetokenize`, `LocalKeyProviderTest`, `AwsKmsKeyProviderTest` (stubbed KMS) | New |
| `TestCreateIdentity`, `TestGetIdentity` (core and api) | `IdentityServiceIT.createThenGet`, `IdentitiesIT.createReturns201WithAnIdtIdAndEveryJblinkField`, `unknownIdentitiesAre404AndBadBodies400` | Ported; `identity.created` is a WEBHOOK outbox row |
| `TestUpdateIdentity` (core and api) | `IdentityServiceIT.updateSetsTheSentFieldsAndMergesMetaData`, `anUpdateWithNothingInItIs400AndAnUnknownIdentity404`, `IdentitiesIT.putUpdatesTheSentFieldsAndAnswersWithAMessage` | Ported |
| `TestGetAllIdentities`, `TestFilterIdentities` | `IdentityServiceIT.listFiltersPagesAndCounts`, `IdentitiesIT.listAndFilterUseTheIdentitiesWhitelist` | Ported (paged by 20; Jblink returns every row without filters) |
| `TestDeleteIdentity` | `IdentityServiceIT.deleteIsHardAndBlockedWhileABalanceReferencesIt`, `IdentitiesIT.deleteIsHardAndRefusedWhileABalanceReferencesTheIdentity`, `IdentitySchemaIT.aBalanceNamingAnIdentityBlocksItsDeletion` | Ported; 409 `GEN_CONFLICT` while referenced (08 §7) |
| `TestTokenizeIdentityField_InvalidField`, `_Success`, `_AlreadyTokenized`, api `TestTokenizeIdentityField` | `IdentityServiceIT.tokenizationErrorsUseTheIdtCodes`, `aTokenizedFieldIsStoredAsAFormatPreservingTokenAndDetokenizes`, `IdentitiesIT.tokenizeSingleFieldsThenDetokenizeThem` | Ported |
| `TestTokenizeIdentity_Success`, api `TestTokenizeIdentityBatch`, `TestDetokenizeIdentityBatch` | `IdentityServiceIT.aBatchTokenizesEveryFieldOrNone`, `IdentitiesIT.batchTokenizeAndDetokenize` | Ported; a batch is all or nothing (Jblink stops part way) |
| `TestDetokenizeIdentityField_NotTokenized`, `TestDetokenizeIdentity_Empty`, api `TestDetokenizeIdentityField` | `IdentityServiceIT.tokenizationErrorsUseTheIdtCodes`, `standardModeStoresTheBareAesGcmToken`, `IdentitiesIT.tokenizeSingleFieldsThenDetokenizeThem` | Ported |
| `TestTokenizationDisabled` | `IdentityTokenizationDisabledIT.tokenizingWithoutAKeyIs403AndLeavesTheIdentityAlone` | Ported (403 `IDT_TOKENIZATION_DISABLED`) |
| `TestGetTokenizedFields` | `IdentitiesIT.tokenizeSingleFieldsThenDetokenizeThem` | Ported (`{tokenized_fields: [...]}`, snake_case names) |
| `TestUpdateIdentityMetadataKeepsTokenizedFields`, `TestPutIdentityCannotChangeTokenizedFields` | `IdentityServiceIT.neitherAnUpdateNorTheMetadataEndpointCanChangeTheTokenizationRecord`, `IdentitiesIT.clientsCannotChangeTheTokenizationRecord`, `IdentitySchemaIT.aMetadataMergeNeverTouchesTokenizedFields` | Ported |
| `TestTokenizeAllPII`, `TestConvertToStructFieldName` | Not ported: no endpoint calls `TokenizeAllPII`; field-name aliases are covered by `tokenizeSingleFieldsThenDetokenizeThem` (`firstName`) | Not applicable |
| (new) a new value for a tokenized field is tokenized again | `IdentityServiceIT.aNewValueForATokenizedFieldIsTokenizedAgain` | New |
| (new) RLS isolation of `identity` (10 §6) | `IdentitySchemaIT.tenantsCannotSeeFilterChangeOrDeleteEachOthersIdentities`, `identityCarriesTheRlsTemplate`, `IdentitiesIT.anotherTenantCannotSeeChangeTokenizeOrDeleteTheIdentity`, `IdentityServiceIT.aBalanceCannotNameAnotherTenantsIdentity` | New |
| (new) a read-only key cannot detokenize | `ScopeMatrixTest.detokenizingNeedsWriteScope`, `IdentitiesIT.aReadOnlyKeyCannotDetokenize` | Deliberate deviation (security over parity, user ruling 2026-11-28): both detokenize routes need `identities:write`; Jblink maps the GET to read |
| (new) PII-in-logs check (09 §2, 10 §4) | `IdentitiesIT.identityFlowsNeverLogPersonalData`, `everyDetokenizeIsAuditedWithFieldNamesOnly` | New |

## `account_test.go`, `api/accounts_test.go`, `database/account_test.go`, `api/model` `TestValidateCreateAccount` (ticket 30)

> **Removed by jledger ticket 04 (D-104.2).** Accounts are gone and these tests were deleted; `SearchAndAccountsRemovedIT` checks that the routes answer 404 `GEN_NOT_FOUND` and that the table is dropped.

| Go scenario | Java test | Status |
|---|---|---|
| `TestCreateAccount` (core), `TestCreateAccount_Success` (database) | `AccountServiceIT.anAccountOnAnExistingBalanceTakesTheBalancesLedgerIdentityAndCurrency`, `AccountsIT.anAccountOnAnExistingBalanceAnswers201InJblinksShapeAndEmbedsOnRequest` | Ported; the balance's ledger, identity and currency override the request |
| (new, D-7) no `balance_id` creates a balance in the same transaction | `AccountServiceIT.withoutABalanceIdANewBalanceIsCreatedAndAnnounced`, `aNumberIsUniqueInTheTenantAndADuplicateLeavesNoBalanceBehind`, `AccountsIT.withoutABalanceIdANewBalanceIsCreatedForTheAccount` | New (`balance.created` WEBHOOK row) |
| `applyAccountName` | `AccountServiceIT.theNameDefaultsToTheOrganisationElseFirstAndLastName` | Ported (organisation name if set, else first + last name) |
| `TestCreateAccountWithExternalGenerator` | `AccountServiceIT.aMissingNumberOrBankNameComesFromTheGeneratorOutsideTheTransaction`, `HttpAccountNumberGeneratorTest.aGetWithTheConfiguredHeadersReturnsTheNumberAndBankName`, `AccountsIT.aMissingNumberComesFromTheGeneratorWithItsAuthorizationHeader` | Ported; called only for a missing number or bank name, before the DB transaction |
| (new) generator error, timeout, bad body | `HttpAccountNumberGeneratorTest.aNon2xxAnswerFailsWithoutEchoingTheBody`, `aSlowGeneratorTimesOut`, `anAnswerWithoutANumberOrBankNameFails`, `anUnreachableGeneratorFails`, `AccountServiceIT.aFailingGeneratorIsAccGenerationFailedAndCreatesNothing`, `AccountsIT.aFailingOrSlowGeneratorIs500AccGenerationFailedAndCreatesNothing` | New (500 `ACC_GENERATION_FAILED`, nothing stored, no body logged) |
| (new) generation disabled and no number | `AccountServiceIT.withoutAGeneratorANumberAndBankNameAreRequired` | New (400 `GEN_VALIDATION_ERROR`; Jblink stores `""`) |
| `TestCreateAccount_QueryError` | `AccountServiceIT.aNumberIsUniqueInTheTenantAndADuplicateLeavesNoBalanceBehind`, `AccountSchemaIT.aNumberIsUniqueWithinItsTenantOnly`, `AccountsIT.aNumberIsUniqueInTheTenantOnly` | Ported as 409 `ACC_DUPLICATE` (D-10: per tenant) |
| api `TestCreateAccount` ("Missing required fields", "Both BalanceId and LedgerId provided"), `TestValidateCreateAccount`, `TestToAccount` | `AccountsIT.invalidRequestsAre400WithTheLegacyErrorsKey` | Ported (legacy `errors` key, Jblink's messages) |
| (new) unknown balance, identity, ledger | `AccountServiceIT.unknownBalancesIdentitiesAndLedgersGiveTheirNotFoundCodes`, `AccountsIT.unknownBalancesIdentitiesAndLedgersGiveTheirNotFoundCodes` | New (`BAL_NOT_FOUND`, `IDT_NOT_FOUND`, `LGR_NOT_FOUND`) |
| `TestGetAccountByID` (core), `TestGetAccountByID_Success`, `_NotFound`, api `TestGetAccount`, `TestGetAccountWithIncludes` | `AccountServiceIT.getEmbedsWhatIsAskedForAndOtherTenantsGet404`, `AccountsIT.anAccountOnAnExistingBalanceAnswers201InJblinksShapeAndEmbedsOnRequest` | Ported (`include=balance,identity,ledger`, comma-separated or repeated; 404 `ACC_NOT_FOUND`) |
| `TestGetAllAccounts` (core, api), `TestGetAllAccounts_Success`, `_Empty`, api `TestFilterAccounts` | `AccountServiceIT.listFiltersPagesAndCounts`, `AccountsIT.listAndFilterUseTheAccountsWhitelist` | Ported (paged by 20; Jblink returns every row without filters) |
| `TestGetAllAccounts_QueryError`, `TestUpdateAccount_*`, `TestDeleteAccount_*`, `TestGetAccountByNumber_*` | n/a | Not applicable (no update, delete or by-number endpoint; sqlmock error paths) |
| api `TestGenerateMockAccount` | `AccountsIT.theMockedAccountIsATenDigitNumberAtJblinkBank` | Ported (10 digits; `accounts` scope) |
| (new) RLS isolation of `accounts` (10 §6) | `AccountSchemaIT.accountsCarryTheRlsTemplate`, `tenantsCannotSeeOrFilterEachOthersAccounts`, `aTransactionWithoutATenantSeesNoAccounts`, `AccountServiceIT.anotherTenantsBalanceIdentityAndLedgerAreNotFound`, `AccountsIT.anotherTenantCannotSeeTheAccount` | New |
| (new) an account blocks the deletion of its identity (08 §7) | `AccountSchemaIT.anAccountBlocksTheDeletionOfItsIdentity`, `AccountServiceIT.aBalanceWithoutAnIdentityKeepsTheRequestsIdentity`, `AccountsIT.anAccountBlocksTheDeletionOfItsIdentity` | New (409 `GEN_CONFLICT`) |
| (new) the scopes of every resource an account request touches (07 §5) | `AccountsIT.includeNeedsTheReadScopeOfEachEmbeddedResource`, `creatingTheBalanceNeedsBalancesWriteAndDefaultingTheNameNeedsIdentitiesRead` | Deliberate deviation (user ruling 2026-11-28, security over parity): Jblink asks only `accounts:write`; here creating a balance needs `balances:write`, defaulting the name `identities:read`, linking an existing `balance_id`/`ledger_id`/`identity_id` its read scope (item 15), each `include` its read scope |

## `lineage_test.go`, `lineage_integration_test.go`, `database/lineage_outbox_test.go` (ticket 37)

| Go scenario | Java test | Status |
|---|---|---|
| `TestSequentialAllocation_FIFO`, `TestCalculateAllocation`, `TestProportionalAllocation` | `LineageAllocationTest` (Jblink literals), plus `allocationsSumToTheDebitCappedAtAvailableAndNeverExceedASource` (jqwik) | Ported; a PROPORTIONAL remainder the last provider cannot hold spills to earlier providers instead of being lost |
| (new) PROPORTIONAL rounding remainder on the last provider | `LineageAllocationTest.proportionalRoundingRemainderLandsOnTheLastProvider`, `LineageIT.proportionalRoundingRemainderLandsOnTheLastProvider` | New (ticket 37) |
| `TestLineageFullFlow`, `TestLineageIntegration_MultiProvider_FIFO`, `TestLineageE2E_DebitFlow_FIFO_ToNonLineageBalance`, `TestLineageIntegration_FundAllocationMetadata` | `LineageIT.fifoSpendsTheOldestProviderFirst`, `aCreditIsMirroredIntoTheProvidersShadowAndTheAggregate` | Ported through the public API (the lineage endpoints are ticket 38) |
| `TestLineageAllocationStrategies`, `TestLineageIntegration_MultiProvider_LIFO`, `_PROPORTIONAL` | `LineageIT.lifoSpendsTheNewestProviderFirst`, `proportionalSpendsProRata` | Ported |
| `TestLineageToLineageTransfer`, `TestLineageE2E_DebitFlow_ToLineageEnabledBalance` | `LineageIT.aTrackedDestinationReceivesTheAllocatedProviders` | Ported |
| `TestValidateLineageProvider` | `LineageIT.aProviderTheTrackedSourceDoesNotHoldIsIgnored`, `aTrackedToTrackedTransferCreditsTheDestinationOnce` | Changed: a tracked source passes provenance only through its allocation; Jblink also credits a provider the source holds, counting the money twice |
| (new) provider names `[A-Za-z0-9][A-Za-z0-9_-]{0,63}` | `LineageTest.providerNamesAreShortAndPlain`, `LineageIT.aProviderNameOutsideTheAllowedCharsetIsRefused` | New (400 `TXN_VALIDATION_ERROR`) |
| (new) lineage metadata is server-owned | `LineageTest.aClientsCreateLosesTheLineageKeys`, `aClientsMetadataUpdateLosesTheLineageKeysOnTransactionsOnly`, `LineageIT.lineageMetadataIsServerOwned` | New (`JBLINK_FUND_ALLOCATION`, `_shadow_for`, `_provider`, `_lineage*`, ...) |
| (new) a client row under a lineage reference is not a lineage step | `LineageIT.aClientTransactionUnderALineageReferenceFailsTheEventLoudly` | New: the event fails (`_shadow_for` must name the original) |
| `TestPrepareLineageOutbox`, `TestInsertLineageOutboxInTx_RealDB` | `LineageIT.aCreditIsMirroredIntoTheProvidersShadowAndTheAggregate` (event payload), `queuedTransactionsGetLineageWhenTheWorkerAppliesThem` | Ported; the generic outbox (ticket 13) replaces `lineage_outbox` |
| `TestRemainingDebitAmount`, `TestProcessLineageFromOutbox`, `TestLineageOutboxProcessor` | `LineageIT.aRedeliveredLineageEventPostsNothingTwice` | Ported; the outbox relay is the processor (1 s, 100, 30 s lease, 5 attempts) |
| `TestClaimPendingOutboxEntries_*` | `OutboxRelayIT` (ticket 13) | Covered by the generic relay |
| (new) split legs | `LineageIT.eachSplitLegIntoATrackedBalanceGetsItsOwnLineage` | New (03 §5) |
| (new) RLS isolation of `lineage_mappings` (10 §6) | `LineageSchemaIT` | New |
| `TestGetIdentityIdentifier` | Not applicable: indicators use the identity id, never the person's name | Changed (PII) |
| `TestGetLineageProvider` | `LineageIT` (provider in `meta_data.JBLINK_LINEAGE_PROVIDER`) | Ported |
| `TestSplitShadowCommit` | `ShadowCommitSplitTest` (Jblink literals) | Ported (ticket 38) |
| `TestLineageInflightHold`, `TestLineageInflightCommit`, `TestLineageInflightVoid` | `LineageInflightIT.shadowsFollowAnInflightHoldThroughPartialCommitCommitAndVoid`, `aPartlyCommittedDebitHoldSpendsByTheStrategyAndAVoidReleasesTheRest` | Ported (ticket 38); shadow work always goes through the outbox (`shadow_commit`/`shadow_void` `LINEAGE` events written with the commit), never synchronously first |
| `TestShadowCommitAmounts`, `TestCommitShadowAmounts`, `TestShadowCommitReference`, `TestProcessLineageFromOutbox_shadowCommitAmounts` | `LineageInflightIT.aRedeliveredShadowCommitAppliesOnce` | Ported; work id `<parent>_<commitId>_<type>` is the dedup key, child references `<commitId>_<shadowId>` matched on `parent_transaction`, shares computed without this commit's own children. Jblink's `owedShadowCommits` is not needed: a parent's lineage events are delivered in order |
| `TestShadowCommitAmounts_queuedCommits`, `TestQueueShadowWork_eligibilityAndParentID` | `LineageInflightIT.aShadowCommitBeforeTheShadowExistsIsRetried` | Ported; the event fails (retried) while the parent's own lineage event is undelivered |
| `TestInflightTransactionNeedsShadowWork` | `LineageInflightIT` (untracked holds write no shadow event; shadows never get nested shadow work) | Ported |
| (new) an inflight release reserves shadow funds | `LineageInflightIT.shadowsFollowAnInflightHoldThroughPartialCommitCommitAndVoid` | New: allocation subtracts the shadow's `inflight_credit_balance`, so two holds never allocate the same funds |
| `TestLineageE2E_GetBalanceLineage_API`, `api.TestGetBalanceLineage` | `LineageInflightIT.balanceLineageMatchesTheJblinkContract`, `unknownIdsAreNotFoundAndAnUntrackedBalanceIsABadRequest` | Ported (fixture `fixtures/jblink/lineage/balance-lineage-response.json`; untracked balance 400 `GEN_BAD_REQUEST`, unknown 404 `BAL_NOT_FOUND`) |
| `TestLineageE2E_GetTransactionLineage_API`, `api.TestGetTransactionLineage` | `LineageInflightIT.transactionLineageMatchesTheJblinkContract`, `unknownIdsAreNotFoundAndAnUntrackedBalanceIsABadRequest` | Ported (fixture `transaction-lineage-response.json`; unknown 404 `TXN_NOT_FOUND`) |
| (new) lineage endpoints: read scope per resource, tenant isolation (07 §5) | `LineageInflightIT.theEndpointsNeedReadScopeAndShowOnlyTheCallersTenant` | New |

## `internal/hooks/*_test.go`, `api/hooks_test.go` (ticket 27)

| Go scenario | Java test | Status |
|---|---|---|
| `TestValidateHook_RetryCountBounds` "leaves an in-range retry count untouched" | `HookRulesTest.RetryCountBounds.leavesAnInRangeRetryCountUntouched` | Ported |
| `TestValidateHook_RetryCountBounds` "caps an excessive retry count", "defaults a negative retry count" | `HookRulesTest.RetryCountBounds.refusesAnExcessiveRetryCount`, `refusesANegativeRetryCount` | Changed: out of 0–10 is 400 `HOOK_INVALID` (ticket 27), not clamped |
| `validateHook` URL/type/timeout defaults | `HookRulesTest.*` | Ported; also: the URL must be absolute http(s), the timeout at most 60 s |
| `TestListHooks` (all, pre, post, empty registry) | `HookServiceIT.listReturnsAllHooksOrThoseOfOneType`, `HooksControllerTest.listReturnsAllHooksOrThoseOfTheGivenType` | Ported |
| `TestListHooks` "duplicate ID is returned once" | n/a | Not applicable (hooks are rows with a unique `hook_id`, D-5) |
| `TestExecuteHookSignature` (signs with the secret, unsigned without) | `HookCallerTest.signsWithTheConfiguredSecretAndNamesTheHook`, `sendsNoSignatureWithoutASecret`, `HookDeliveryIT.preAndPostHooksFireForAQueuedTransactionSignedWithTheTenantSecret` | Ported; the secret is the tenant's `webhook_secret` (07 §9), not a server key |
| `TestEnsureHookManagementAuthorized` (master allowed, API key denied) | `HooksControllerTest.theMasterKeyRegistersAHookWith201`, `anyOtherCallerIsRefusedWithMasterKeyRequired`, `aTenantAdminJwtAndAHooksScopedKeyMayManageHooks` | Ported; `tenant_admin` and `hooks:*` also allowed (07 §5) |
| `TestRegisterHook` (invalid JSON, valid), `TestUpdateHook` (invalid JSON) | `HooksControllerTest.anUnreadableBodyIsHookInvalidInTheBareShape`, `theMasterKeyRegistersAHookWith201` | Ported (bare envelope, 06 §1) |
| `TestGetHook` not found, `TestDeleteHook` non-existent | `HooksControllerTest.anUnknownHookIsHookNotFoundInTheBareShape`, `HookServiceIT.anUnknownHookIsHookNotFound` | Ported |
| (new) RLS isolation of `hooks` | `HookIsolationIT.*`, `HookServiceIT.anotherTenantsHooksAreInvisible` | New (10 §6) |
| (new) cache TTL 5 m, tenant key, eviction after commit | `HookQueueIT.*`, `HookServiceIT.everyChangeEvictsTheTenantsCacheAfterCommit`, `aChangeThatRollsBackEvictsNothing` | New (08 §2) |
| (new) pre queued non-blocking, post via outbox in the ledger transaction | `HookEventsIT.*` | New (D-12, 03 §4) |
| (new) per-hook timeout, retry_count, last_run/last_success, inactive and cross-tenant hooks never called | `HookCallerTest.aSlowerAnswerThanTheHooksTimeoutThrows`, `HookDeliveryIT.*`, `HookWorkerTimeoutTest.*` | New (08 §2, 07 §3) |

## `database/balance_at_time_*_test.go`, `effective_date_test.go`, `api/balance_api_test.go` at-time and snapshot cases (ticket 31)

| Go scenario | Java test | Status |
|---|---|---|
| `TestGetBalanceAtTime_RealDB`, `TestGetBalanceAtTime_EffectiveDateOverridesCreatedAt_RealDB` | `BalanceHistoryServiceIT.fromSourceReplaysEveryAppliedRowEffectiveByTheTimestamp` | Ported |
| `TestGetBalanceAtTime_SnapshotSeq_RealDB` | `BalanceHistoryServiceIT.theSnapshotPathAddsBackdatedRowsAfterItAndSubtractsRowsEffectiveAfterTheTimestamp`, `theLatestSnapshotWithASequenceIsTheStartPoint`, `aTimestampBeforeEverySnapshotStartsFromZero` | Ported |
| `TestGetBalanceAtTime_SnapshotSeqMatchesFromSource_RealDB` | `BalanceHistoryServiceIT.theSnapshotPath…`, `BalanceHistoryIT.snapshotsRunInTheBackgroundAndTheSnapshotPathMatchesTheSource` | Ported |
| `TestTakeBalanceSnapshots_RecordsLastAppliedSeq_RealDB` | `BalanceSnapshotServiceIT.aSnapshotHoldsTheSixFieldsAndTheLastAppliedRow`, `onlyMetaDataOfASnapshotCanChange` | Ported; INFLIGHT rows are not `last_tx` |
| `TestTakeBalanceSnapshots_SameDayLegacySnapshotDoesNotBlock_RealDB` | n/a | Not applicable: there are no pre-sequence (legacy) snapshots; `uq_snapshot_balance_day` allows one snapshot per balance per UTC day (02 §2.9) |
| `TestGetBalanceAtTime_NonUTCSession_RealDB`, `TestGetBalanceAtTime_TargetTimeOffset_RealDB` | `BalanceHistoryIT.theBalanceAtAnInstantIsTheSameWhateverOffsetItIsWrittenIn` | Ported; columns are `TIMESTAMPTZ`, so the session zone does not matter |
| `TestSetTransactionMetadata_EffectiveDateDefault` | `TransactionServiceIT.aSyncTransferIsAppliedToBothBalancesInOneStep` (ticket 08) | Ported earlier |
| api `TestGetBalanceAtTime` (valid, invalid timestamp, not found) | `BalanceHistoryIT.theBalanceAtAnInstant…`, `aMissingOrMalformedTimestampIs400AndAnUnknownBalance404` | Ported; a missing `timestamp` is 400 `BAL_INVALID_TIMESTAMP` (ticket 31), where Jblink used now |
| api `TestTakeBalanceSnapshots` (default, invalid batch size) | `BalanceHistoryIT.snapshotsRunInTheBackground…`, `anInvalidBatchSizeIs400`, `snapshottingNeedsBalancesWrite` | Ported |
| (new) at most one snapshot per balance per UTC day, across batches and runs | `BalanceSnapshotServiceIT.atMostOneSnapshotPerBalancePerUtcDayAcrossBatches`, `BalanceSnapshotJobIT.aSecondRunTheSameDayWritesNothing` | New (10 §4) |
| (new) daily job: `@Scheduled` cron in UTC, ShedLock-guarded, one node of many runs | `BalanceSnapshotJobIT.theJobIsScheduledByCronInUtc`, `ofNodesTickingTogetherOneSnapshotsEveryTenant` | New (09 §5) |
| (new) RLS isolation of `balance_snapshots` | `BalanceSnapshotServiceIT.snapshotsAreTenantIsolated`, `BalanceHistoryServiceIT.anUnknownOrForeignBalanceIsNotFound` | New (10 §6) |

## `model/chain_test.go`, `chain_worker_test.go` (ticket 32)

| Go scenario | Java test | Status |
|---|---|---|
| `TestComputeChainHash` (deterministic and 64-hex, prev hash changes the result, any field change, timezone-normalized) | `ChainHashTest.*` | Ported; expected hashes pinned from Jblink's algorithm run in Go, including a fractional `created_at` and a NULL column |
| `TestChain_SealsTransactions` (sealed, then a second pass seals nothing) | `HashChainServiceIT.sealsEveryRowInApplyOrderAndASecondPassSealsNothing`, `eachLinkPointsAtThePreviousHeadAndTheStateAdvances` | Ported; per tenant |
| `TestChainProcessor_ChainsAcrossTicks` | `HashChainJobIT.queuedRowsAppliedByTheWorkerAreSealedInApplyOrder` | Ported; queue copies applied by the partition worker are sealed in `id` order |
| `TestChain_ConcurrentChainersSerialize` | `HashChainServiceIT.concurrentSealersNeverAssignTheSameSequenceOrForkTheChain`, `HashChainJobIT.nodesTickingTogetherNeverForkTheChain` | Ported |
| `TestVerifyChain` (intact, tampered hash, non-contiguous seq) | `ChainReplayTest.*` | Ported; also a broken `chain_prev_hash`, a tampered column, and `chain_state` disagreeing with the rows |
| (new) trailing delay and bounded batches | `HashChainServiceIT.sealsOnlyRowsOlderThanTheCutoffInBoundedBatches` | New (03 §13) |
| (new) one chain per tenant from genesis; tenants seeded, a missing `chain_state` row created before sealing | `HashChainServiceIT.aNewTenantIsSeededAtGenesis`, `eachTenantHasItsOwnChainFromGenesis`, `aTenantWithoutChainStateGetsOneBeforeSealing`, `chainSequencesAreUniquePerTenantOnly` | New (02 §2.10, §4) |
| (new) sealed rows stay immutable outside the chain columns | `HashChainServiceIT.aSealedRowStaysImmutableOutsideTheChainColumns` | New (02 §2.7) |
| (new) a row tampered with through the admin role, or behind the trigger's back, is reported exactly | `HashChainServiceIT.aStoredHashTamperedThroughTheAdminRoleIsReportedAtThatRow`, `anAmountChangedBehindTheTriggersBackIsReportedAtThatRow` | New (10 §5) |
| `cmd/verify_chain.go` (exit non-zero on a broken link) | `VerifyChainCommandIT.exitsZeroForIntactChainsAndNonZeroAtTheFirstDivergence` | Ported; per tenant, `--tenant=<id>` selects one |
| (new) `GET /admin/verify-chain`, platform admin only | `AdminVerifyChainIT.*` | New (03 §13, 07 §1) |
| (new) `ledger.chain.*` gauges, tenant tag only when enabled; sealer off by default | `ChainMetricsTest.*`, `HashChainJobIT.queuedRows…`, `HashChainDisabledIT.noSealingJobRunsByDefault` | New (09 §2) |
| (new) RLS isolation of `chain_state` | `HashChainServiceIT.chainStateIsTenantIsolated` | New (10 §6) |
| (new) verification after sealing 1M rows | `HashChainScaleIT.verificationPassesAfterSealingOneMillionRows` (`@Tag("slow")`, `./gradlew :ledger-service:slowTest`) | New (10 §5 phase 6 exit) |

## `internal/pg-backups/*_test.go`, `api/admin.go` backup handlers (ticket 39)

| Go scenario | Java test | Status |
|---|---|---|
| `TestBackupToDisk_Success` | `PgDumpBackupServiceTest.aDiskBackupWritesTheDumpUnderTheDayDirectory`, `BackupIT.aPlatformAdminBackupWritesANonEmptyDumpFile` | Ported; files are `<UTC day>/<db>-<HHmmss>.sql` |
| `TestBackupToDisk_PgDumpFails`, `TestBackupToDisk_UnreachableDatabase`, `TestBackupManager_BackupToDisk_UnreachableDB` | `PgDumpBackupServiceTest.aNonZeroExitIsAdminBackupFailedAndLeavesNoFile`, `BackupIT.aFailingPgDumpIsAdminBackupFailedAndLeavesNoFile` | Ported; 500 `ADMIN_BACKUP_FAILED`, no partial file |
| `TestBackupToDisk_NoFileProduced` | `PgDumpBackupServiceTest.anEmptyDumpIsAdminBackupFailed` | Ported |
| `TestBackupManager_BackupToDisk_InvalidDSN` | `PgDumpBackupServiceTest.aNonPostgresUrlIsRefusedWithoutEchoingIt` | Changed: refused at start-up (the admin JDBC URL) |
| `TestBackupManager_BackupToS3_FailsOnBackup` | `BackupIT.aFailingS3BackupAbortsTheMultipartUpload`, `S3StreamUploaderIT.aFailureBeforeCompletionAbortsTheUpload` | Ported; the multipart upload is aborted |
| `TestBackupManager_Struct`, `TestBackupManager_BackupToDisk_ContextCancellation` | n/a | Not applicable (Go struct shape; a dump is bounded by `ledger.backup.timeout` instead) |
| (new) `/backup-s3` restores into a fresh database with matching row counts | `BackupIT.anS3BackupRestoresIntoAFreshDatabaseWithMatchingRowCounts` | New (ticket 39) |
| (new) streamed in parts, no staging; missing bucket created on request | `S3StreamUploaderIT.aDumpLargerThanAPartArrivesIntactInAFreshlyCreatedBucket`, `aMissingBucketIsAFailureWhenNotAskedToCreateIt` | New (08 §9) |
| (new) tenant master key, API keys (`*:*`, `backup:*`) and tenant JWTs get 403; no dump runs | `BackupIT.tenantCallersAreRefusedWith403AndNoDumpRuns` | New (05 §12, 07 §1) |
| (new) the password only in the child's environment; audit per attempt | `PgDumpBackupServiceTest.theConnectionReachesPgDumpThroughItsEnvironmentAndNeverItsArguments`, `aSuccessfulBackupIsAudited` | New (07 §11) |
| (new) the image's `pg_dump` 18 and the compose wiring, end to end | Manual smoke test of the 26–40 final fix pass: `docker build .` (its `pg_dump --version` check passes), `docker compose up ledger`, then `GET /backup` and `GET /backup-s3` with the platform key both answer 200 `"backup successful"`; the dump is `<day>/ledger-<HHmmss>.sql` (mode 600, owner `ledger`) and MinIO's `ledger-backups` bucket is created on first use; without a key the endpoints answer 401 | Verified 2026-11-28 (not automated: needs image builds) |
| (review) `V39.1__backup_read_grants.sql` least privilege | — | Reviewed: V1's default privileges already give `ledger_admin` SELECT on every table and sequence `ledger_owner` creates, so V39.1 adds only SELECT on `flyway_schema_history` (created before V1), which `pg_dump` must read. No narrower grant is possible while backups run as `ledger_admin`; the file is kept as merged |
