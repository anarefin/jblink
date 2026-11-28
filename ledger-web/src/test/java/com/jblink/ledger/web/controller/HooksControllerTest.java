package com.jblink.ledger.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewHook;
import com.jblink.ledger.web.config.WebHttpConfiguration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * API slice of {@code /hooks} over the real security chain (05 §12, 07 §5, 06 §1; ticket 27). Ports
 * Jblink {@code api/hooks_test.go}: {@code TestEnsureHookManagementAuthorized} (master key allowed,
 * API key denied), {@code TestRegisterHook} (invalid JSON, valid registration), {@code
 * TestUpdateHook} (invalid JSON), {@code TestGetHook} (not found), {@code TestListHooks} (all, by
 * type) and {@code TestDeleteHook} (non-existent).
 */
@WebMvcTest(
    value = HooksController.class,
    // The app's JsonConfiguration (snake_case, 05 API-2) is not part of this slice.
    properties = "spring.jackson.property-naming-strategy=SNAKE_CASE")
@Import({SecurityConfiguration.class, WebHttpConfiguration.class})
class HooksControllerTest {

  static final String TENANT = "tnt_hooks";
  static final String BODY =
      "{\"name\":\"audit\",\"url\":\"https://hooks.example/a\",\"type\":\"PRE_TRANSACTION\"}";
  static final Hook HOOK =
      new Hook(
          "hook_1",
          "audit",
          "https://hooks.example/a",
          HookType.PRE_TRANSACTION,
          true,
          30,
          3,
          Instant.parse("2026-11-28T10:00:00Z"),
          null,
          null);

  @MockitoBean HookService hooks;
  @MockitoBean TenantService tenantService;
  @MockitoBean ApiKeyService apiKeyService;

  @Autowired MockMvcTester mvc;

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

  /** A {@code tenant_admin} JWT is the tenant master key (07 §4.2). */
  static RequestPostProcessor tenantAdminJwt() {
    return authentication(
        LedgerAuthentication.jwt("admin@tenant", TENANT, new Caller.MasterKey(), false));
  }

  @Test
  void theMasterKeyRegistersAHookWith201() {
    given(hooks.create(any())).willReturn(HOOK);

    assertThat(post("/hooks", BODY, master()))
        .hasStatus(201)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"id\":\"hook_1\",\"name\":\"audit\",\"url\":\"https://hooks.example/a\","
                + "\"type\":\"PRE_TRANSACTION\",\"active\":true,\"timeout\":30,\"retry_count\":3,"
                + "\"created_at\":\"2026-11-28T10:00:00Z\"}");
    verify(hooks)
        .create(
            new NewHook("audit", "https://hooks.example/a", "PRE_TRANSACTION", null, null, null));
  }

  @Test
  void allFieldsArePassedOn() {
    given(hooks.create(any())).willReturn(HOOK);

    post(
        "/hooks",
        "{\"name\":\"n\",\"url\":\"http://h\",\"type\":\"POST_TRANSACTION\",\"active\":false,"
            + "\"timeout\":5,\"retry_count\":0}",
        master());

    verify(hooks).create(new NewHook("n", "http://h", "POST_TRANSACTION", false, 5, 0));
  }

  @Test
  void aTenantAdminJwtAndAHooksScopedKeyMayManageHooks() {
    given(hooks.list(null)).willReturn(List.of(HOOK));

    assertThat(call(HttpMethod.GET, "/hooks", tenantAdminJwt())).hasStatusOk();
    assertThat(call(HttpMethod.GET, "/hooks", apiKey("hooks:*"))).hasStatusOk();
  }

  // 07 §5, Jblink "API key is denied": every hook endpoint needs master, tenant_admin or hooks:*.
  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "POST, /hooks",
    "GET, /hooks",
    "GET, /hooks/hook_1",
    "PUT, /hooks/hook_1",
    "DELETE, /hooks/hook_1"
  })
  void anyOtherCallerIsRefusedWithMasterKeyRequired(String method, String path) {
    for (RequestPostProcessor caller :
        List.of(apiKey("hooks:read", "hooks:write", "hooks:delete"), apiKey("ledgers:*"))) {
      assertThat(call(HttpMethod.valueOf(method), path, caller))
          .hasStatus(403)
          .bodyJson()
          .extractingPath("$.error_detail.code")
          .isEqualTo("AUTH_MASTER_KEY_REQUIRED");
    }
    verifyNoInteractions(hooks);
  }

  // Jblink "Invalid JSON": a body that is not a hook is HOOK_INVALID in the bare shape.
  @Test
  void anUnreadableBodyIsHookInvalidInTheBareShape() {
    assertThat(post("/hooks", "{not json", master()))
        .hasStatus(400)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"code\":\"HOOK_INVALID\",\"message\":\"invalid hook data\",\"details\":null,"
                + "\"error_detail\":{\"code\":\"HOOK_INVALID\",\"message\":\"invalid hook data\","
                + "\"details\":null}}");
    assertThat(put("/hooks/hook_1", "{\"retry_count\":\"many\"}", master()))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("HOOK_INVALID");
    verifyNoInteractions(hooks);
  }

  @Test
  void aValidationFailureIsAnsweredInTheBareShape() {
    given(hooks.create(any()))
        .willThrow(
            new ValidationException(
                ErrorCode.HOOK_INVALID, "retry_count must be between 0 and 10"));

    assertThat(post("/hooks", BODY, master()))
        .hasStatus(400)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"code\":\"HOOK_INVALID\",\"message\":\"retry_count must be between 0 and 10\","
                + "\"details\":null,\"error_detail\":{\"code\":\"HOOK_INVALID\","
                + "\"message\":\"retry_count must be between 0 and 10\",\"details\":null}}");
  }

  // Jblink "Hook not found" / "Delete non-existent hook".
  @Test
  void anUnknownHookIsHookNotFoundInTheBareShape() {
    given(hooks.get("hook_x"))
        .willThrow(new NotFoundException(ErrorCode.HOOK_NOT_FOUND, "hook not found"));
    willThrow(new NotFoundException(ErrorCode.HOOK_NOT_FOUND, "hook not found"))
        .given(hooks)
        .delete("hook_x");

    for (MvcTestResult result :
        List.of(
            call(HttpMethod.GET, "/hooks/hook_x", master()),
            call(HttpMethod.DELETE, "/hooks/hook_x", master()))) {
      assertThat(result)
          .hasStatus(404)
          .bodyJson()
          .isStrictlyEqualTo(
              "{\"code\":\"HOOK_NOT_FOUND\",\"message\":\"hook not found\",\"details\":null,"
                  + "\"error_detail\":{\"code\":\"HOOK_NOT_FOUND\",\"message\":\"hook not found\","
                  + "\"details\":null}}");
    }
  }

  @Test
  void getAndUpdateAnswer200WithTheHook() {
    given(hooks.get("hook_1")).willReturn(HOOK);
    given(hooks.update(eq("hook_1"), any())).willReturn(HOOK);

    assertThat(call(HttpMethod.GET, "/hooks/hook_1", master()))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.id")
        .isEqualTo("hook_1");
    assertThat(put("/hooks/hook_1", BODY, master())).hasStatusOk();
    verify(hooks)
        .update(
            "hook_1",
            new NewHook("audit", "https://hooks.example/a", "PRE_TRANSACTION", null, null, null));
  }

  // Jblink "List all hooks" / "List hooks by type".
  @Test
  void listReturnsAllHooksOrThoseOfTheGivenType() {
    given(hooks.list(null)).willReturn(List.of(HOOK));
    given(hooks.list(HookType.POST_TRANSACTION)).willReturn(List.of());

    assertThat(call(HttpMethod.GET, "/hooks", master()))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$[0].id")
        .isEqualTo("hook_1");
    assertThat(call(HttpMethod.GET, "/hooks?type=POST_TRANSACTION", master()))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo("[]");
    assertThat(call(HttpMethod.GET, "/hooks?type=SOMETIMES", master()))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("HOOK_INVALID");
  }

  @Test
  void deleteAnswersTheJblinkMessage() {
    assertThat(call(HttpMethod.DELETE, "/hooks/hook_1", master()))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo("{\"message\":\"hook deleted successfully\"}");
    verify(hooks).delete("hook_1");
  }

  private MvcTestResult post(String path, String body, RequestPostProcessor caller) {
    return mvc.post()
        .uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .with(caller)
        .exchange();
  }

  private MvcTestResult put(String path, String body, RequestPostProcessor caller) {
    return mvc.put()
        .uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .with(caller)
        .exchange();
  }

  private MvcTestResult call(HttpMethod method, String path, RequestPostProcessor caller) {
    return mvc.method(method)
        .uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .content(method == HttpMethod.POST || method == HttpMethod.PUT ? BODY : "")
        .with(caller)
        .exchange();
  }
}
