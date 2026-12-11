package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.oneOf;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.impl.ExportServiceImpl;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.MinioTestContainer;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Jledger 17: {@code POST /admin/exports} streams the ledger's transactions and balance snapshots
 * as CSV into a MinIO Testcontainer; {@code GET /admin/exports/{id}} goes from pending/running to
 * done with the object keys and row counts. The class has a database of its own: an export and an
 * EOD run cover the whole ledger.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.business.timezone=Asia/Dhaka",
      "ledger.export.bucket=" + AdminExportIT.BUCKET,
      "ledger.export.access-key=" + MinioTestContainer.ACCESS_KEY,
      "ledger.export.secret-key=" + MinioTestContainer.SECRET_KEY,
      "ledger.export.prefix=it",
      "ledger.export.after-eod=true"
    })
class AdminExportIT {

  static final String DATABASE = "app_admin_export_it";
  static final String BUCKET = "jblink-export-it";
  static final ZoneId DHAKA = ZoneId.of("Asia/Dhaka");

  static S3Client s3;

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @DynamicPropertySource
  static void minio(DynamicPropertyRegistry registry) {
    registry.add("ledger.export.endpoint", MinioTestContainer::endpoint);
  }

  @AfterAll
  static void close() {
    if (s3 != null) {
      s3.close();
    }
  }

  @LocalServerPort int port;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired BalanceSnapshotService snapshots;
  @Autowired EodService eod;
  @Autowired ExportService exportService;
  @Autowired io.micrometer.core.instrument.MeterRegistry meters;

  @Test
  void anExportStreamsTheLedgersRowsAsCsvToMinio() throws SQLException {
    List<String> mine = new ArrayList<>();
    transfers(3, mine);
    snapshots.takeSnapshots(1000);
    String today = LocalDate.now(DHAKA).toString();

    String id =
        asAdmin()
            .body(
                Map.of(
                    "from", today,
                    "to", today,
                    "kinds", List.of("transactions", "balance_snapshots")))
            .post("/admin/exports")
            .then()
            .statusCode(202)
            .body("export_id", startsWith("exp_"))
            .body("status", oneOf("pending", "running", "done"))
            .body("trigger", equalTo("API"))
            .body("bucket", equalTo(BUCKET))
            .extract()
            .path("export_id");

    JsonPath done = awaitDone(id);
    assertThat(done.getString("status")).isEqualTo("done");
    assertThat(done.getString("started_at")).isNotNull();
    assertThat(done.getString("completed_at")).isNotNull();
    String txnKey = done.getString("object_keys.transactions");
    String snapKey = done.getString("object_keys.balance_snapshots");
    assertThat(txnKey).isEqualTo("it/" + id + "/transactions.csv");
    assertThat(snapKey).isEqualTo("it/" + id + "/balance_snapshots.csv");
    // Every transaction created today (other tests of this class add theirs to the same database).
    int expected = transactionsCreatedOn(LocalDate.parse(today));
    assertThat(expected).isGreaterThanOrEqualTo(3);
    assertThat(done.getInt("row_counts.transactions")).isEqualTo(expected);

    String txnCsv = object(txnKey);
    List<String> lines = txnCsv.lines().toList();
    assertThat(lines.getFirst()).startsWith("transaction_id,parent_transaction,reference,source,");
    assertThat(lines).hasSize(1 + expected);
    for (String t : mine) {
      assertThat(lines)
          .anySatisfy(l -> assertThat(l).startsWith(t + ",").contains(",USD,APPLIED,"));
    }

    String snapCsv = object(snapKey);
    List<String> snapLines = snapCsv.lines().toList();
    assertThat(snapLines.getFirst()).startsWith("business_date,snapshot_time,balance_id,");
    assertThat(snapLines).hasSize(1 + done.getInt("row_counts.balance_snapshots"));
    assertThat(done.getInt("row_counts.balance_snapshots")).isGreaterThanOrEqualTo(2);
  }

  // ledger.export.after-eod: a passed EOD run exports its business date.
  @Test
  void aPassedEodRunExportsItsBusinessDate() throws SQLException {
    List<String> mine = new ArrayList<>();
    transfers(2, mine);
    LocalDate today = LocalDate.now(DHAKA);
    EodService.Outcome outcome = eod.close(today, 1000);
    assertThat(outcome.run().passed()).isTrue();

    String id;
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT export_id FROM ledger.exports WHERE trigger = 'EOD'"
                    + " AND from_date = CAST(? AS date) AND to_date = from_date")) {
      ps.setString(1, today.toString());
      try (ResultSet rs = ps.executeQuery()) {
        assertThat(rs.next()).isTrue();
        id = rs.getString(1);
      }
    }
    JsonPath done = awaitDone(id);
    assertThat(done.getString("trigger")).isEqualTo("EOD");
    int expected = transactionsCreatedOn(today);
    assertThat(expected).isGreaterThanOrEqualTo(2);
    assertThat(done.getInt("row_counts.transactions")).isEqualTo(expected);
    String txnCsv = object(done.getString("object_keys.transactions"));
    for (String t : mine) {
      assertThat(txnCsv).contains(t);
    }
    assertThat(object(done.getString("object_keys.balance_snapshots"))).contains(today + ",");
  }

  // An export left pending by a node that died is marked failed by the recovery sweep, and counted.
  @Test
  void aStaleExportIsMarkedFailedByTheRecoverySweep() throws SQLException {
    transfers(1, new ArrayList<>());
    String id = "exp_stale_" + UUID.randomUUID();
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.exports"
                    + " (export_id, from_date, to_date, kinds, trigger, status, created_at)"
                    + " VALUES (?, DATE '2020-01-01', DATE '2020-01-01',"
                    + " ARRAY['transactions'], 'API', 'pending', now() - interval '2 hours')")) {
      ps.setString(1, id);
      ps.executeUpdate();
    }
    double before = staleFailures();

    assertThat(exportService.failStale()).isEqualTo(1);

    JsonPath failed = asAdmin().get("/admin/exports/" + id).then().extract().jsonPath();
    assertThat(failed.getString("status")).isEqualTo("failed");
    assertThat(failed.getString("error")).contains("did not finish");
    assertThat(staleFailures()).isEqualTo(before + 1);
    assertThat(exportService.failStale()).isZero();
  }

  private double staleFailures() {
    return meters.find(ExportServiceImpl.FAILED_METRIC).tag("reason", "stale").counters().stream()
        .mapToDouble(io.micrometer.core.instrument.Counter::count)
        .sum();
  }

  @Test
  void aRangeWithNothingInItGivesHeaderOnlyFiles() {
    transfers(1, new ArrayList<>());
    String id =
        asAdmin()
            .body(Map.of("from", "2020-01-01", "to", "2020-01-31"))
            .post("/admin/exports")
            .then()
            .statusCode(202)
            .body("kinds", equalTo(List.of("transactions", "balance_snapshots")))
            .extract()
            .path("export_id");
    JsonPath done = awaitDone(id);
    assertThat(done.getInt("row_counts.transactions")).isZero();
    assertThat(object(done.getString("object_keys.transactions")).lines()).hasSize(1);
  }

  @Test
  void badRequestsAreRefused() {
    asAdmin()
        .body(Map.of("from", "2026-02-01", "to", "2026-01-01"))
        .post("/admin/exports")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));
    asAdmin()
        .body(Map.of("from", "2026-01-01", "to", "2026-01-02", "kinds", List.of("ledgers")))
        .post("/admin/exports")
        .then()
        .statusCode(400);
    asAdmin()
        .body(Map.of("to", "2026-01-02"))
        .post("/admin/exports")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_MISSING_PARAMETER"));
    asAdmin()
        .get("/admin/exports/exp_missing")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("GEN_NOT_FOUND"));
  }

  @Test
  void callersWithoutTheAdminRoleAreRefused() {
    for (String caller : List.of(TestCallers.POSTER, TestCallers.READER, TestCallers.OPS_RECON)) {
      TestCallers.as(port, caller)
          .body(Map.of("from", "2026-01-01", "to", "2026-01-01"))
          .post("/admin/exports")
          .then()
          .statusCode(403)
          .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
    }
    given()
        .port(port)
        .contentType(ContentType.JSON)
        .body(Map.of("from", "2026-01-01", "to", "2026-01-01"))
        .post("/admin/exports")
        .then()
        .statusCode(401)
        .body("error_detail.code", equalTo("AUTH_MISSING_PRINCIPAL"));
  }

  private JsonPath awaitDone(String id) {
    List<String> seen = new ArrayList<>();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(100))
        .until(() -> {
          String status =
              asAdmin().get("/admin/exports/" + id).then().statusCode(200).extract().path("status");
          seen.add(status);
          return status.equals("done") || status.equals("failed");
        });
    assertThat(seen).allMatch(s -> List.of("pending", "running", "done").contains(s));
    return asAdmin().get("/admin/exports/" + id).then().statusCode(200).extract().jsonPath();
  }

  private void transfers(int count, List<String> ids) {
    String ledger =
        ledgers.create(new NewLedger("export-" + UUID.randomUUID(), Map.of())).ledgerId();
    String balance =
        balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
    for (int i = 0; i < count; i++) {
      ids.add(
          transactions
              .record(
                  new NewTransaction(
                      BigDecimal.ONE,
                      null,
                      100,
                      "ref_" + UUID.randomUUID(),
                      "export, \"quoted\"",
                      "USD",
                      "@World",
                      balance,
                      true,
                      BigDecimal.ZERO,
                      false,
                      false,
                      true,
                      null,
                      null,
                      null,
                      null,
                      Map.of()))
              .transactionId());
    }
  }

  /** The transactions an export of business date {@code date} covers: created on it, in Dhaka. */
  private static int transactionsCreatedOn(LocalDate date) throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.transactions"
                    + " WHERE created_at >= ? AND created_at < ?")) {
      ps.setObject(1, startOf(date));
      ps.setObject(2, startOf(date.plusDays(1)));
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    }
  }

  private static OffsetDateTime startOf(LocalDate date) {
    return date.atStartOfDay(DHAKA).toOffsetDateTime().withOffsetSameInstant(ZoneOffset.UTC);
  }

  private static synchronized String object(String key) {
    if (s3 == null) {
      s3 =
          S3Client.builder()
              .endpointOverride(URI.create(MinioTestContainer.endpoint()))
              .region(Region.of(MinioTestContainer.REGION))
              .credentialsProvider(
                  StaticCredentialsProvider.create(
                      AwsBasicCredentials.create(
                          MinioTestContainer.ACCESS_KEY, MinioTestContainer.SECRET_KEY)))
              .forcePathStyle(true)
              .build();
    }
    return s3.getObjectAsBytes(b -> b.bucket(BUCKET).key(key)).asString(StandardCharsets.UTF_8);
  }

  private RequestSpecification asAdmin() {
    return TestCallers.as(port, TestCallers.ADMIN);
  }
}
