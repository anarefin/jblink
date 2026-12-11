package com.jblink.ledger.app.runner;

import com.jblink.ledger.app.config.LedgerProperties;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.TenancyProperties;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tenant start-up work (09 §1.1, §5): the bootstrap default tenant ({@code
 * ledger.tenancy.bootstrap.master-key}, from {@code JBLINK_SERVER_SECRET_KEY}; its name and
 * timezone from {@code JBLINK_DEFAULT_TENANT_NAME} / {@code _TIMEZONE}) when serving, and
 * the {@code --ledger.command=create-tenant --name=<name> [--master-key-out=<file>]} command.
 * Master keys are never logged: the CLI writes the key to the file (mode 600) or, without one, to
 * stdout.
 */
@Configuration(proxyBeanMethods = false)
public class TenantCommandConfiguration {

  private static final Logger log = LoggerFactory.getLogger(TenantCommandConfiguration.class);

  @Bean
  ApplicationRunner ledgerBootstrapTenantRunner(
      LedgerProperties ledger, TenancyProperties tenancy, TenantService tenants) {
    return args -> {
      String secret = tenancy.bootstrap().masterKey();
      if (ledger.command() != null || secret == null || secret.isBlank()) {
        return;
      }
      tenants
          .bootstrapDefaultTenant(
              tenancy.bootstrap().name(), tenancy.bootstrap().timezone(), secret.trim())
          .ifPresent(created -> {
            String id = created.tenant().tenantId();
            log.info(
                "Created the default tenant {}; its master key is mk_{}_<JBLINK_SERVER_SECRET_KEY>",
                id,
                id);
          });
    };
  }

  @Bean
  ApplicationRunner ledgerCreateTenantCommand(LedgerProperties ledger, TenantService tenants) {
    return args -> {
      if (ledger.isCreateTenant()) {
        createTenant(args, tenants, System.out);
      }
    };
  }

  static void createTenant(ApplicationArguments args, TenantService tenants, PrintStream stdout)
      throws IOException {
    String name = option(args, "name");
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("create-tenant needs --name=<tenant name>");
    }
    CreatedTenant created = tenants.create(NewTenant.named(name.trim(), null));
    String out = option(args, "master-key-out");
    if (out == null || out.isBlank()) {
      stdout.println(created.masterKey());
    } else {
      writePrivate(Path.of(out), created.masterKey());
    }
    log.info(
        "Command '{}' created tenant {}{}",
        LedgerProperties.CREATE_TENANT,
        created.tenant().tenantId(),
        out == null ? "" : "; master key written to " + out);
  }

  private static void writePrivate(Path file, String content) throws IOException {
    if (Files.notExists(file)
        && file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }
    Files.writeString(
        file,
        content + System.lineSeparator(),
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE);
  }

  private static @org.jspecify.annotations.Nullable String option(
      ApplicationArguments args, String name) {
    List<String> values = args.getOptionValues(name);
    return values == null || values.isEmpty() ? null : values.getLast();
  }
}
