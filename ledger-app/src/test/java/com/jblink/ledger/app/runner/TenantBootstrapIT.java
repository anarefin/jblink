package com.jblink.ledger.app.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.jblink.ledger.LedgerApplication;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

/** 09 §1.1 and §5: the bootstrap default tenant and the {@code create-tenant} CLI command. */
@ExtendWith(OutputCaptureExtension.class)
class TenantBootstrapIT {

  static final String BOOTSTRAP_SECRET = "bootstrap-secret-0123456789";

  @Test
  void theDefaultTenantIsCreatedOnceWhenNoTenantExists(CapturedOutput output) {
    String url = LedgerContainers.createMigratedDatabase("bootstrap_tenant_it");
    String[] args = args(url, "--ledger.tenancy.bootstrap.master-key=" + BOOTSTRAP_SECRET);

    String tenantId;
    try (ConfigurableApplicationContext context =
        SpringApplication.run(LedgerApplication.class, args)) {
      TenantService tenants = context.getBean(TenantService.class);
      List<Tenant> all = tenants.list(10, 0);
      assertThat(all).singleElement().extracting(Tenant::name).isEqualTo("default");
      tenantId = all.getFirst().tenantId();
      assertThat(tenants.authenticateMasterKey("mk_" + tenantId + "_" + BOOTSTRAP_SECRET))
          .isEqualTo(tenantId);
    }
    try (ConfigurableApplicationContext context =
        SpringApplication.run(LedgerApplication.class, args)) {
      assertThat(context.getBean(TenantService.class).list(10, 0))
          .extracting(Tenant::tenantId)
          .containsExactly(tenantId);
    }
    assertThat(output.getAll())
        .contains("Created the default tenant " + tenantId)
        .doesNotContain(BOOTSTRAP_SECRET);
  }

  // Jledger 09 (Q1): JBLINK_DEFAULT_TENANT_NAME / _TIMEZONE reach the bootstrapped tenant.
  @Test
  void theDefaultTenantTakesItsNameAndTimezoneFromTheEnvironment() {
    String url = LedgerContainers.createMigratedDatabase("bootstrap_tenant_tz_it");
    String[] args =
        args(
            url,
            "--ledger.tenancy.bootstrap.master-key=" + BOOTSTRAP_SECRET,
            "--ledger.tenancy.bootstrap.name=MFS",
            "--ledger.tenancy.bootstrap.timezone=Asia/Kolkata");

    try (ConfigurableApplicationContext context =
        SpringApplication.run(LedgerApplication.class, args)) {
      assertThat(context.getBean(TenantService.class).list(10, 0))
          .singleElement()
          .satisfies(
              t -> {
                assertThat(t.name()).isEqualTo("MFS");
                assertThat(t.timezone()).isEqualTo("Asia/Kolkata");
              });
    }
  }

  @Test
  void anInvalidBootstrapTimezoneFailsStartUp() {
    String url = LedgerContainers.createMigratedDatabase("bootstrap_tenant_badtz_it");

    Throwable failure =
        catchThrowable(() ->
            SpringApplication.run(
                    LedgerApplication.class,
                    args(
                        url,
                        "--ledger.tenancy.bootstrap.master-key=" + BOOTSTRAP_SECRET,
                        "--ledger.tenancy.bootstrap.timezone=Mars/Olympus"))
                .close());

    assertThat(failure).hasStackTraceContaining("ledger.tenancy.bootstrap.timezone");
  }

  @Test
  void createTenantCommandWritesTheMasterKeyToAFileAndServesNothing(
      @TempDir Path dir, CapturedOutput output) throws Exception {
    String url = LedgerContainers.createMigratedDatabase("create_tenant_command_it");
    Path out = dir.resolve("master.key");

    String tenantId;
    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class,
            args(
                url,
                "--ledger.command=create-tenant",
                "--name=Cli Co",
                "--master-key-out=" + out))) {
      List<Tenant> all = context.getBean(TenantService.class).list(10, 0);
      assertThat(all).singleElement().extracting(Tenant::name).isEqualTo("Cli Co");
      tenantId = all.getFirst().tenantId();
      String key = Files.readString(out).trim();
      assertThat(key).startsWith("mk_" + tenantId + "_");
      assertThat(context.getBean(TenantService.class).authenticateMasterKey(key))
          .isEqualTo(tenantId);
      assertThat(output.getAll()).doesNotContain(key);
    }
  }

  @Test
  void createTenantCommandNeedsAName() {
    String url = LedgerContainers.createMigratedDatabase("create_tenant_noname_it");

    Throwable failure =
        catchThrowable(() ->
            SpringApplication.run(
                    LedgerApplication.class, args(url, "--ledger.command=create-tenant"))
                .close());

    assertThat(failure).hasStackTraceContaining("--name");
  }

  private static String[] args(String url, String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--spring.main.web-application-type=none",
                "--spring.datasource.hikari.minimum-idle=1",
                "--spring.datasource.hikari.maximum-pool-size=4",
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=" + LedgerContainers.APP_USER,
                "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
                "--ledger.datasource.admin.password=" + LedgerContainers.ADMIN_PASSWORD,
                "--ledger.tenancy.master-key-bcrypt-cost=4",
                "--spring.data.redis.url=" + LedgerContainers.redisUrl()));
    args.addAll(List.of(extra));
    return args.toArray(String[]::new);
  }
}
