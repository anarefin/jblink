package com.jblink.ledger.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.SearchService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.ReindexProgress;
import com.jblink.ledger.web.config.WebHttpConfiguration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * API slice of {@code POST/GET /search/reindex} over the real security chain (05 §10, 06 §3, 07 §1,
 * §5; ticket 34). Ports Jblink {@code api/search_api_test.go} {@code TestReindexProgressLifecycle}
 * (404 before any start, 202 with progress, progress afterwards) and the 409 of {@code
 * TestReindexConflictWithTypesense}.
 */
@WebMvcTest(
    value = {SearchReindexController.class, SearchController.class},
    properties = "spring.jackson.property-naming-strategy=SNAKE_CASE")
@Import({SecurityConfiguration.class, WebHttpConfiguration.class})
class SearchReindexControllerTest {

  static final String TENANT = "tnt_reindex";
  static final ReindexProgress RUNNING =
      new ReindexProgress(
          ReindexProgress.IN_PROGRESS,
          "indexing_balances",
          10,
          4,
          List.of(),
          Instant.parse("2026-11-28T10:00:00Z"),
          null,
          false,
          null,
          null,
          1000);

  @MockitoBean SearchReindexService reindex;
  @MockitoBean SearchService search;
  @MockitoBean TenantService tenantService;
  @MockitoBean ApiKeyService apiKeyService;

  @Autowired MockMvcTester mvc;

  @BeforeEach
  void enabled() {
    given(reindex.enabled()).willReturn(true);
  }

  static RequestPostProcessor master() {
    return authentication(LedgerAuthentication.masterKey(TENANT));
  }

  static RequestPostProcessor apiKey(String... scopes) {
    return authentication(
        LedgerAuthentication.apiKey(
            TENANT,
            new Caller.ApiKey(
                "api_key_1", "owner", List.of(scopes), Instant.now().plus(1, ChronoUnit.DAYS))));
  }

  MvcTestResult post(RequestPostProcessor who, String body) {
    return mvc.post()
        .uri("/search/reindex")
        .with(who)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  @Test
  void aStartIs202WithTheMessageAndProgressForTheCallersTenant() {
    given(reindex.start(TENANT, 50)).willReturn(new SearchReindexService.Start(true, RUNNING));

    MvcTestResult r = post(master(), "{\"batch_size\":50}");

    assertThat(r).hasStatus(202);
    assertThat(r).bodyJson().extractingPath("$.message").isEqualTo("Reindex operation started");
    assertThat(r).bodyJson().extractingPath("$.progress.status").isEqualTo("in_progress");
    assertThat(r).bodyJson().extractingPath("$.progress.processed_records").isEqualTo(4);
    assertThat(r).bodyJson().extractingPath("$.progress.batch_size").isEqualTo(1000);
  }

  // User ruling (Jblink api/search_api_test.go:87): a batch_size <= 0, > 1000 or not an integer
  // falls back to the default (0 here; SearchReindexer.begin makes it 1000) and the reindex starts.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"0", "-1", "1001", "1000000000000", "1.5", "\"50\"", "null", "true"})
  void anOutOfRangeOrNonIntegerBatchSizeFallsBackToTheDefault(String value) {
    given(reindex.start(TENANT, 0)).willReturn(new SearchReindexService.Start(true, RUNNING));

    assertThat(post(master(), "{\"batch_size\":" + value + "}")).hasStatus(202);
    verify(reindex).start(TENANT, 0);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {1, 1000})
  void theRangeLimitsAreAccepted(int value) {
    given(reindex.start(TENANT, value)).willReturn(new SearchReindexService.Start(true, RUNNING));
    assertThat(post(master(), "{\"batch_size\":" + value + "}")).hasStatus(202);
  }

  // The same ruling: a malformed or non-object body starts with the default as well.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"not json", "[1]", "42", "\"x\""})
  void aBodyThatIsNotAJsonObjectFallsBackToTheDefault(String body) {
    given(reindex.start(TENANT, 0)).willReturn(new SearchReindexService.Start(true, RUNNING));

    assertThat(post(master(), body)).hasStatus(202);
    verify(reindex).start(TENANT, 0);
  }

  // Jblink: an empty body, or one without batch_size, starts with the default batch size.
  @Test
  void noBodyOrNoBatchSizeUsesTheDefault() {
    given(reindex.start(eq(TENANT), anyInt()))
        .willReturn(new SearchReindexService.Start(true, RUNNING));

    assertThat(post(master(), "{}")).hasStatus(202);
    assertThat(mvc.post().uri("/search/reindex").with(master()).exchange()).hasStatus(202);
    verify(reindex, org.mockito.Mockito.times(2)).start(TENANT, 0);
  }

  @Test
  void aStartWhileOneRunsIs409WithTheRunningProgress() {
    given(reindex.start(TENANT, 0)).willReturn(new SearchReindexService.Start(false, RUNNING));

    MvcTestResult r = post(master(), "{}");

    assertThat(r).hasStatus(409);
    assertThat(r)
        .bodyJson()
        .extractingPath("$.error_detail.code")
        .isEqualTo("SRCH_REINDEX_IN_PROGRESS");
    assertThat(r)
        .bodyJson()
        .extractingPath("$.error")
        .isEqualTo("A reindex operation is already in progress");
    assertThat(r).bodyJson().extractingPath("$.progress.phase").isEqualTo("indexing_balances");
  }

  @Test
  void progressIs200WithTheCallersLatestReindex() {
    given(reindex.progress(TENANT)).willReturn(Optional.of(RUNNING));

    MvcTestResult r = mvc.get().uri("/search/reindex").with(master()).exchange();

    assertThat(r).hasStatus(200);
    assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("in_progress");
    assertThat(r).bodyJson().extractingPath("$.total_records").isEqualTo(10);
    assertThat(r).bodyJson().extractingPath("$.started_at").isEqualTo("2026-11-28T10:00:00Z");
  }

  @Test
  void progressBeforeAnyStartIs404NotStarted() {
    given(reindex.progress(TENANT)).willReturn(Optional.empty());

    MvcTestResult r = mvc.get().uri("/search/reindex").with(master()).exchange();

    assertThat(r).hasStatus(404);
    assertThat(r)
        .bodyJson()
        .extractingPath("$.error_detail.code")
        .isEqualTo("SRCH_REINDEX_NOT_STARTED");
  }

  // 08 §4.
  @Test
  void bothEndpointsAre503WhileSearchIsDisabled() {
    given(reindex.enabled()).willReturn(false);

    MvcTestResult start = post(master(), "{}");
    MvcTestResult progress = mvc.get().uri("/search/reindex").with(master()).exchange();

    assertThat(start).hasStatus(503);
    assertThat(start).bodyJson().extractingPath("$.error_detail.code").isEqualTo("SRCH_FAILED");
    assertThat(progress).hasStatus(503);
    assertThat(progress).bodyJson().extractingPath("$.error_detail.code").isEqualTo("SRCH_FAILED");
    verify(reindex, never()).start(org.mockito.ArgumentMatchers.any(), anyInt());
  }

  // 08 §4, 07 §1: the platform admin reindexes every tenant.
  @Test
  void thePlatformAdminStartsAndWatchesTheAllTenantsReindex() {
    given(reindex.start(isNull(), eq(0))).willReturn(new SearchReindexService.Start(true, RUNNING));
    given(reindex.progress(null)).willReturn(Optional.of(RUNNING));

    RequestPostProcessor admin = authentication(LedgerAuthentication.platformAdmin());
    assertThat(post(admin, "{}")).hasStatus(202);
    assertThat(mvc.get().uri("/search/reindex").with(admin).exchange()).hasStatus(200);
    verify(reindex).start(null, 0);
  }

  // The admin path is only /search/reindex: other tenant routes still need a tenant.
  @Test
  void thePlatformAdminStillHasNoTenantElsewhere() {
    MvcTestResult r =
        mvc.post()
            .uri("/search/ledgers")
            .with(authentication(LedgerAuthentication.platformAdmin()))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"q\":\"*\"}")
            .exchange();
    assertThat(r).hasStatus(401);
    assertThat(r)
        .bodyJson()
        .extractingPath("$.error_detail.code")
        .isEqualTo("AUTH_MISSING_PRINCIPAL");
  }

  // 07 §5: POST needs search:write, GET search:read.
  @Test
  void anApiKeyNeedsSearchWriteToStartAndSearchReadToWatch() {
    given(reindex.progress(TENANT)).willReturn(Optional.of(RUNNING));

    MvcTestResult start = post(apiKey("search:read"), "{}");
    assertThat(start).hasStatus(403);
    assertThat(start)
        .bodyJson()
        .extractingPath("$.error_detail.code")
        .isEqualTo("AUTH_INSUFFICIENT_PERMISSIONS");
    assertThat(mvc.get().uri("/search/reindex").with(apiKey("search:read")).exchange())
        .hasStatus(200);
    verify(reindex, never()).start(org.mockito.ArgumentMatchers.any(), anyInt());
  }
}
