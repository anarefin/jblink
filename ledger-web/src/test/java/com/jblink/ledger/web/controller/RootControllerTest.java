package com.jblink.ledger.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.service.HealthService;
import com.jblink.ledger.service.model.HealthStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(RootController.class)
@Import(SecurityConfiguration.class)
class RootControllerTest {

  /** The security filter chain authenticates master keys through it. */
  @MockitoBean com.jblink.ledger.service.TenantService tenantService;

  @MockitoBean com.jblink.ledger.service.ApiKeyService apiKeyService;

  @Autowired MockMvcTester mvc;

  @MockitoBean HealthService healthService;

  @Test
  void rootAnswersServerRunningWithoutCredentials() {
    assertThat(mvc.get().uri("/"))
        .hasStatusOk()
        .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
        .hasBodyTextEqualTo("\"server running...\"");
  }

  @Test
  void healthIsUpWhileTheDatabaseIsReachable() {
    given(healthService.databaseHealth()).willReturn(HealthStatus.UP);

    assertThat(mvc.get().uri("/health"))
        .hasStatusOk()
        .bodyJson()
        .isLenientlyEqualTo("{\"status\":\"UP\"}");
  }

  @Test
  void healthIsDownWith503WhenTheDatabaseIsUnreachable() {
    given(healthService.databaseHealth()).willReturn(HealthStatus.DOWN);

    assertThat(mvc.get().uri("/health"))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .isLenientlyEqualTo("{\"status\":\"DOWN\"}");
  }

  @Test
  void otherPathsRequireCredentials() {
    assertThat(mvc.get().uri("/balances")).hasStatus(HttpStatus.UNAUTHORIZED);
  }
}
