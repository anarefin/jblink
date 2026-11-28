package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.LocalJwtIssuer;
import com.jblink.ledger.testsupport.MinioTestContainer;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * Ticket 39 end to end (08 §9, 05 §12, 07 §1): {@code GET /backup} writes a {@code pg_dump} file,
 * {@code GET /backup-s3} streams one into MinIO that restores into a fresh database with the same
 * rows, tenant callers are refused before {@code pg_dump} runs, and every failure is 500 {@code
 * ADMIN_BACKUP_FAILED} with the partial multipart upload aborted.
 *
 * <p>The test host has no {@code pg_dump} 18, so {@code ledger.backup.pg-dump-command} is a script
 * that runs the PostgreSQL container's own {@code pg_dump} through {@code docker exec}, forwarding
 * the libpq environment the application sets (the password never appears on a command line). A flag
 * file makes the script fail after writing part of a dump instead.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BackupIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.backup.s3.bucket=" + BackupIT.BUCKET,
      "ledger.backup.s3.region=" + MinioTestContainer.REGION,
      "ledger.backup.s3.path-style=true",
      "ledger.backup.s3.prefix=it/",
      "ledger.backup.s3.access-key-id=" + MinioTestContainer.ACCESS_KEY,
      "ledger.backup.s3.secret-access-key=" + MinioTestContainer.SECRET_KEY
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class BackupIT {

  static final String PLATFORM_KEY = "platform-it-key-backup-0123456789";
  static final String BUCKET = "ledger-backups-it";
  static final LocalJwtIssuer IDP = LocalJwtIssuer.shared();
  static final Path WORK = createWorkDirectory();
  static final Path DIR = WORK.resolve("backups");
  static final Path FAIL_FLAG = WORK.resolve("fail");

  static S3Client s3;

  @DynamicPropertySource
  static void backup(DynamicPropertyRegistry registry) {
    registry.add("ledger.backup.dir", DIR::toString);
    registry.add("ledger.backup.pg-dump-command", () -> pgDumpScript().toString());
    registry.add("ledger.backup.s3.endpoint", MinioTestContainer::endpoint);
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDP::issuer);
    registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDP::jwkSetUri);
    registry.add(
        "spring.security.oauth2.resourceserver.jwt.audiences", () -> LocalJwtIssuer.AUDIENCE);
  }

  @BeforeAll
  static void bucket() {
    s3 =
        S3Client.builder()
            .endpointOverride(URI.create(MinioTestContainer.endpoint()))
            .region(Region.of(MinioTestContainer.REGION))
            .forcePathStyle(true)
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(
                        MinioTestContainer.ACCESS_KEY, MinioTestContainer.SECRET_KEY)))
            .build();
    s3.createBucket(r -> r.bucket(BUCKET));
  }

  @AfterAll
  static void closeClient() {
    s3.close();
  }

  @LocalServerPort int port;

  String tenant;
  String master;

  @BeforeEach
  void tenant() {
    Map<String, String> t = TestTenants.create(port, PLATFORM_KEY);
    tenant = t.get("tenant_id");
    master = t.get("master_key");
  }

  @AfterEach
  void succeedAgain() throws IOException {
    Files.deleteIfExists(FAIL_FLAG);
  }

  // 08 §9: /backup writes a pg_dump file under ledger.backup.dir and answers "backup successful".
  @Test
  void aPlatformAdminBackupWritesANonEmptyDumpFile(CapturedOutput output) throws IOException {
    Response response = platform().get("/backup");

    assertSuccessful(response);
    Path dump = newestDump();
    assertThat(dump.getFileName().toString()).matches("ledger-\\d{6}\\.sql");
    assertThat(dump.getParent().getFileName().toString()).matches("\\d{4}-\\d{2}-\\d{2}");
    assertThat(Files.size(dump)).isPositive();
    assertThat(Files.readString(dump)).contains("CREATE TABLE ledger.transactions");
    assertThat(output)
        .contains("audit event=backup principal=platform_admin target=dir outcome=success");
  }

  // 07 §1: a JWT with role platform_admin is the platform admin as well.
  @Test
  void aPlatformAdminJwtMayBackUp() {
    String token = IDP.token("ops-1").claim("roles", List.of("platform_admin")).sign();

    assertSuccessful(given().port(port).auth().oauth2(token).get("/backup"));
  }

  // 08 §9, 09 §1.1: the S3 dump restores into a fresh database with the same rows.
  @Test
  void anS3BackupRestoresIntoAFreshDatabaseWithMatchingRowCounts(CapturedOutput output)
      throws Exception {
    seedTenantData();

    assertSuccessful(platform().get("/backup-s3"));

    S3Object object = newestObject();
    assertThat(object.key()).matches("it/\\d{4}-\\d{2}-\\d{2}/ledger-\\d{6}\\.sql");
    assertThat(object.size()).isPositive();
    Path local = WORK.resolve("download-" + UUID.randomUUID() + ".sql");
    s3.getObject(r -> r.bucket(BUCKET).key(object.key()), local);

    String database = "restore_" + UUID.randomUUID().toString().replace("-", "");
    restore(local, database);

    Map<String, Long> source = tenantRowCounts(LedgerContainers.jdbcUrl());
    Map<String, Long> restored = tenantRowCounts(LedgerContainers.jdbcUrl(database));
    assertThat(restored).isEqualTo(source);
    assertThat(source.get("transactions")).isPositive();
    assertThat(source.get("balances")).isGreaterThanOrEqualTo(2L);
    assertThat(output)
        .contains("audit event=backup principal=platform_admin target=s3 outcome=success");
  }

  // 05 §12, 07 §1: tenant credentials never trigger a backup, whatever their scopes.
  @Test
  void tenantCallersAreRefusedWith403AndNoDumpRuns() throws IOException {
    String apiKey = apiKey(List.of("*:*"));
    String backupKey = apiKey(List.of("backup:*"));
    String tenantJwt =
        IDP.token("user-1")
            .claim("ledger.tenant_id", tenant)
            .claim("roles", List.of("tenant_admin"))
            .sign();
    long files = dumpFileCount();
    long objects = objectCount();

    for (String path : List.of("/backup", "/backup-s3")) {
      for (RequestSpecification caller :
          List.of(
              key(master),
              key(apiKey),
              key(backupKey),
              given().port(port).auth().oauth2(tenantJwt))) {
        caller
            .get(path)
            .then()
            .statusCode(403)
            .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
      }
    }

    assertThat(dumpFileCount()).isEqualTo(files);
    assertThat(objectCount()).isEqualTo(objects);
  }

  // 06 §1, §3: a failing pg_dump is 500 ADMIN_BACKUP_FAILED in the nested backup envelope.
  @Test
  void aFailingPgDumpIsAdminBackupFailedAndLeavesNoFile(CapturedOutput output) throws IOException {
    long files = dumpFileCount();
    Files.writeString(FAIL_FLAG, "1");

    assertBackupFailed(platform().get("/backup"));

    assertThat(dumpFileCount()).isEqualTo(files);
    assertThat(output)
        .contains("backup to dir failed")
        .contains("pg_dump exited with 2")
        .contains("audit event=backup principal=platform_admin target=dir outcome=failure")
        .doesNotContain(LedgerContainers.ADMIN_PASSWORD);
  }

  // 06 §1: a dump failing mid-stream aborts the multipart upload: no object, no orphaned parts.
  @Test
  void aFailingS3BackupAbortsTheMultipartUpload(CapturedOutput output) throws IOException {
    long objects = objectCount();
    Files.writeString(FAIL_FLAG, "1");

    assertBackupFailed(platform().get("/backup-s3"));

    assertThat(objectCount()).isEqualTo(objects);
    assertThat(s3.listMultipartUploads(r -> r.bucket(BUCKET)).uploads()).isEmpty();
    assertThat(output)
        .contains("backup to s3 failed")
        .contains("audit event=backup principal=platform_admin target=s3 outcome=failure")
        .doesNotContain(LedgerContainers.ADMIN_PASSWORD)
        .doesNotContain(MinioTestContainer.SECRET_KEY);
  }

  private static void assertSuccessful(Response response) {
    response.then().statusCode(200).contentType(ContentType.JSON);
    assertThat(response.asString()).isEqualTo("\"backup successful\"");
  }

  private static void assertBackupFailed(Response response) {
    response
        .then()
        .statusCode(500)
        .body("error.code", equalTo("ADMIN_BACKUP_FAILED"))
        .body("error.message", equalTo("error creating backup"))
        .body("error_detail.code", equalTo("ADMIN_BACKUP_FAILED"))
        .body("error_detail.message", equalTo("error creating backup"));
  }

  private RequestSpecification platform() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY);
  }

  private RequestSpecification key(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private String apiKey(List<String> scopes) {
    return key(master)
        .contentType(ContentType.JSON)
        .body(
            Map.of(
                "name",
                "backup-it",
                "owner",
                "it",
                "scopes",
                scopes,
                "expires_at",
                java.time.Instant.now().plusSeconds(86_400).toString()))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private void seedTenantData() {
    String ledger =
        key(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "backup-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    List<String> balances = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      balances.add(
          key(master)
              .contentType(ContentType.JSON)
              .body(Map.of("ledger_id", ledger, "currency", "USD"))
              .post("/balances")
              .then()
              .statusCode(201)
              .extract()
              .path("balance_id"));
    }
    Map<String, Object> transfer = new LinkedHashMap<>();
    transfer.put("amount", 12.34);
    transfer.put("precision", 100);
    transfer.put("currency", "USD");
    transfer.put("reference", "backup_" + UUID.randomUUID());
    transfer.put("source", balances.get(0));
    transfer.put("destination", balances.get(1));
    transfer.put("allow_overdraft", true);
    transfer.put("skip_queue", true);
    transfer.put("description", "backup it");
    key(master)
        .contentType(ContentType.JSON)
        .body(transfer)
        .post("/transactions")
        .then()
        .statusCode(201);
  }

  /** Restores a plain dump into a new database with the container's psql, as the superuser. */
  private static void restore(Path dump, String database) throws Exception {
    var postgres = LedgerContainers.postgres();
    try (Connection c = LedgerContainers.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + database);
    }
    String inContainer = "/tmp/" + dump.getFileName();
    postgres.copyFileToContainer(MountableFile.forHostPath(dump), inContainer);
    ExecResult result =
        postgres.execInContainer(
            "psql",
            "-q",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            postgres.getUsername(),
            "-d",
            database,
            "-f",
            inContainer);
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
  }

  /** Rows of this test's tenant in every ledger table with a tenant_id, plus its tenants row. */
  private Map<String, Long> tenantRowCounts(String url) throws SQLException {
    var postgres = LedgerContainers.postgres();
    Map<String, Long> counts = new LinkedHashMap<>();
    try (Connection c =
        DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword())) {
      List<String> tables = new ArrayList<>();
      try (Statement s = c.createStatement();
          ResultSet r =
              s.executeQuery(
                  "SELECT table_name FROM information_schema.columns WHERE table_schema = 'ledger'"
                      + " AND column_name = 'tenant_id' AND table_name IN (SELECT table_name FROM"
                      + " information_schema.tables WHERE table_schema = 'ledger' AND table_type ="
                      + " 'BASE TABLE') ORDER BY table_name")) {
        while (r.next()) {
          tables.add(r.getString(1));
        }
      }
      for (String table : tables) {
        try (PreparedStatement p =
            c.prepareStatement("SELECT count(*) FROM ledger." + table + " WHERE tenant_id = ?")) {
          p.setString(1, tenant);
          try (ResultSet r = p.executeQuery()) {
            r.next();
            counts.put(table, r.getLong(1));
          }
        }
      }
    }
    return counts;
  }

  private static Path newestDump() throws IOException {
    try (Stream<Path> files = Files.walk(DIR)) {
      return files
          .filter(p -> p.toString().endsWith(".sql"))
          .max(Comparator.comparing(BackupIT::modified))
          .orElseThrow();
    }
  }

  private static java.nio.file.attribute.FileTime modified(Path p) {
    try {
      return Files.getLastModifiedTime(p);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static long dumpFileCount() throws IOException {
    if (!Files.exists(DIR)) {
      return 0;
    }
    try (Stream<Path> files = Files.walk(DIR)) {
      return files.filter(Files::isRegularFile).count();
    }
  }

  private static S3Object newestObject() {
    return s3.listObjectsV2(r -> r.bucket(BUCKET)).contents().stream()
        .max(Comparator.comparing(S3Object::lastModified).thenComparing(S3Object::key))
        .orElseThrow();
  }

  private static long objectCount() {
    return s3.listObjectsV2(r -> r.bucket(BUCKET)).keyCount();
  }

  private static Path createWorkDirectory() {
    try {
      return Files.createTempDirectory("ledger-backup-it");
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /**
   * The stand-in {@code pg_dump}: the container's own, reached with {@code docker exec}. {@code -e
   * NAME} without a value forwards the variable from this process's environment.
   */
  private static Path pgDumpScript() {
    String container = LedgerContainers.postgres().getContainerId();
    String docker =
        Stream.of("/usr/local/bin/docker", "/opt/homebrew/bin/docker", "/usr/bin/docker")
            .filter(p -> Files.isExecutable(Path.of(p)))
            .findFirst()
            .orElse("docker");
    String script =
        """
        #!/bin/sh
        if [ -f '%s' ]; then
          echo '-- partial dump'
          echo 'pg_dump: error: simulated failure' >&2
          exit 2
        fi
        exec '%s' exec -e PGPASSWORD -e PGUSER -e PGDATABASE -e PGCONNECT_TIMEOUT \\
          -e PGHOST=127.0.0.1 -e PGPORT=5432 '%s' pg_dump "$@"
        """
            .formatted(FAIL_FLAG, docker, container);
    try {
      Path path = WORK.resolve("pg_dump.sh");
      Files.writeString(path, script, StandardCharsets.UTF_8);
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
      return path;
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
