package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;

import com.jblink.ledger.integration.reconciliation.AddressPolicy;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.sun.net.httpserver.HttpServer;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * Ticket 35 over HTTP against PostgreSQL: {@code POST /reconciliation/upload} (08 §5.1, 05 §11, 07
 * §10, API-8). Ports the upload scenarios of Blnk {@code api/reconciliation_api_test.go}.
 *
 * <p>The statement server runs on loopback, so this test allows loopback addresses; the
 * private-address refusal itself is proven by {@code UploadUrlGuardTest}. The multipart limit is
 * lowered to 1 MB so the 413 case stays small.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + ReconciliationUploadIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "spring.servlet.multipart.max-file-size=1MB",
      "spring.servlet.multipart.max-request-size=1MB",
      "ledger.reconciliation.upload-domain-whitelist=localhost",
      "ledger.reconciliation.upload-url-timeout=2s"
    })
@Import({LedgerContainersConfiguration.class, ReconciliationUploadIT.LoopbackAllowed.class})
class ReconciliationUploadIT {

  static final String PLATFORM_KEY = "platform-it-key-recon-upload-01";
  static final String HEADER = "amount,currency,reference,description,date\n";

  @TestConfiguration(proxyBeanMethods = false)
  static class LoopbackAllowed {
    @Bean
    @Primary
    AddressPolicy loopbackAllowed() {
      return address -> address.isLoopbackAddress() || AddressPolicy.PUBLIC_ONLY.allows(address);
    }
  }

  static HttpServer statements;

  @LocalServerPort int port;

  String master;
  String tenantId;
  String source;

  @BeforeAll
  static void startStatementServer() throws IOException {
    statements = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    statements.createContext("/data.csv", e -> reply(e, 200, csv(2)));
    statements.createContext("/data.json", e -> reply(e, 200, "[" + jsonRow(1) + "]"));
    statements.createContext("/error", e -> reply(e, 500, "boom"));
    statements.createContext(
        "/redirect-out",
        e -> {
          e.getResponseHeaders()
              .add("Location", "http://127.0.0.1:" + statementPort() + "/data.csv");
          e.sendResponseHeaders(302, -1);
          e.close();
        });
    statements.createContext(
        "/redirect-in",
        e -> {
          e.getResponseHeaders().add("Location", "/data.csv");
          e.sendResponseHeaders(302, -1);
          e.close();
        });
    statements.createContext(
        "/slow",
        e -> {
          try {
            Thread.sleep(4_000);
          } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
          }
          reply(e, 200, csv(2));
        });
    statements.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    statements.start();
  }

  @AfterAll
  static void stopStatementServer() {
    statements.stop(0);
  }

  @BeforeEach
  void tenant() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    master = created.get("master_key");
    tenantId = created.get("tenant_id");
    source = "bank-" + UUID.randomUUID();
  }

  // TestUploadExternalData: Valid CSV upload
  @Test
  void aCsvFileIsStoredRowByRowUnderANewUploadId() {
    String body =
        "ID,Amount,Currency,Reference,Description,Date\n"
            + "ext_1,100.50,USD,ref_1,test row,2024-01-01T10:00:00Z\n"
            + "ext_2,200.00,USD,ref_2,test row two,2024-01-02T10:00:00Z\n";
    String upload =
        uploadFile("data.csv", body)
            .statusCode(200)
            .body("upload_id", matchesPattern("upload_[0-9a-f-]{36}"))
            .body("record_count", equalTo(2))
            .body("source", equalTo(source))
            .extract()
            .path("upload_id");

    assertThat(stored("upload_id = '" + upload + "' ORDER BY id"))
        .containsExactly(
            "ext_1|100.50|USD|ref_1|test row|" + source,
            "ext_2|200.00|USD|ref_2|test row two|" + source);
  }

  // TestUploadExternalData: Valid JSON upload
  @Test
  void aJsonFileIsStored() {
    uploadFile("data.json", "[" + jsonRow(1) + "]")
        .statusCode(200)
        .body("record_count", equalTo(1));
    assertThat(stored("source = '" + source + "'")).hasSize(1);
  }

  @Test
  void aLargeFileIsStoredInFullAcrossSeveralBatches() {
    uploadFile("big.csv", csv(2_345)).statusCode(200).body("record_count", equalTo(2_345));
    assertThat(count()).isEqualTo(2_345);
  }

  // TestUploadExternalData: Missing file part
  @Test
  void neitherFileNorUrlIs400() {
    assertError(
        as(master).multiPart("source", source).post("/reconciliation/upload").then(),
        400,
        "RECON_UPLOAD_FAILED");
    as(master).post("/reconciliation/upload").then().statusCode(400);
  }

  // TestUploadExternalData: CSV missing required columns (Blnk: 500; ticket 35: 400)
  @Test
  void aFileMissingAColumnOrWithABadRowIs400AndStoresNothing() {
    assertError(uploadFile("data.csv", "Foo,Bar\n1,2\n"), 400, "RECON_UPLOAD_FAILED")
        .body("error", equalTo("required column 'amount' not found in CSV"));

    String badLast = csv(1_500) + "oops,USD,r,d,2024-01-01T00:00:00Z\n";
    assertError(uploadFile("data.csv", badLast), 400, "RECON_UPLOAD_FAILED")
        .body("error", equalTo("row 1501: invalid amount"));
    assertThat(count()).isZero();
  }

  @Test
  void aRepeatedStatementIdInOneUploadIs400AndStoresNothing() {
    String body =
        "id,amount,currency,reference,description,date\n"
            + "x,1,USD,r,d,2024-01-01\n"
            + "x,2,USD,r,d,2024-01-01\n";
    assertError(uploadFile("data.csv", body), 400, "RECON_UPLOAD_FAILED");
    assertThat(count()).isZero();
  }

  // TestUploadExternalData_RejectsOversizedBody
  @Test
  void aFileOverTheUploadLimitIs413() {
    assertError(
            uploadFile("big.csv", HEADER + "a".repeat(2 * 1024 * 1024)),
            413,
            "GEN_PAYLOAD_TOO_LARGE")
        .body("error", containsString("exceeds the maximum allowed size"));
  }

  // TestUploadExternalData_URLDownload: url field points to valid CSV
  @Test
  void aUrlFormFieldIsFetchedAndStored() {
    as(master)
        .multiPart("source", source)
        .multiPart("url", statementUrl("/data.csv"))
        .post("/reconciliation/upload")
        .then()
        .statusCode(200)
        .body("upload_id", matchesPattern("upload_.*"))
        .body("record_count", equalTo(2))
        .body("source", equalTo(source));
    assertThat(count()).isEqualTo(2);
  }

  // TestUploadExternalData_URLDownload: JSON body url points to valid CSV
  @Test
  void aJsonOrUrlEncodedBodyWithAUrlIsFetchedAndStored() {
    as(master)
        .contentType(ContentType.JSON)
        .body(Map.of("url", statementUrl("/data.csv"), "source", source))
        .post("/reconciliation/upload")
        .then()
        .statusCode(200)
        .body("record_count", equalTo(2))
        .body("source", equalTo(source));
    as(master)
        .contentType(ContentType.URLENC)
        .formParam("url", statementUrl("/data.json"))
        .formParam("source", source)
        .post("/reconciliation/upload")
        .then()
        .statusCode(200)
        .body("record_count", equalTo(1));
    assertThat(count()).isEqualTo(3);
  }

  // TestUploadExternalData_URLDownload: both file and url present, file wins
  @Test
  void aFileWinsOverAUrl() {
    as(master)
        .multiPart("source", source)
        .multiPart("url", statementUrl("/data.csv"))
        .multiPart("file", "one.csv", csv(1).getBytes(StandardCharsets.UTF_8), "text/csv")
        .post("/reconciliation/upload")
        .then()
        .statusCode(200)
        .body("record_count", equalTo(1));
  }

  @Test
  void aRelativeRedirectToTheSameWhitelistedHostIsFollowed() {
    uploadUrl(statementUrl("/redirect-in")).statusCode(200).body("record_count", equalTo(2));
  }

  // TestUploadExternalData_URLDownload: url field with invalid scheme
  @Test
  void aMalformedUrlIs400UrlInvalid() {
    for (String url :
        List.of(
            "ftp://localhost/x.csv",
            "file:///etc/passwd",
            "not a url",
            "http://",
            "http://user:pass@localhost/x.csv")) {
      assertError(uploadUrl(url), 400, "RECON_UPLOAD_URL_INVALID");
    }
  }

  // TestUploadExternalData_URLWhitelist: host not in whitelist; 07 §10 redirect hop
  @Test
  void aHostOutsideTheWhitelistIsRefusedAlsoAfterARedirect() {
    assertError(
        uploadUrl("http://127.0.0.1:" + statementPort() + "/data.csv"),
        400,
        "RECON_UPLOAD_HOST_NOT_ALLOWED");
    assertError(uploadUrl(statementUrl("/redirect-out")), 400, "RECON_UPLOAD_HOST_NOT_ALLOWED");
    assertThat(count()).isZero();
  }

  // TestUploadExternalData_URLDownload: server returns an error; _URLWhitelist: timeout enforced
  @Test
  void aFailingOrSlowServerIs500ProcessingFailed() {
    assertError(uploadUrl(statementUrl("/error")), 500, "RECON_UPLOAD_PROCESSING_FAILED");
    long start = System.nanoTime();
    assertError(uploadUrl(statementUrl("/slow")), 500, "RECON_UPLOAD_PROCESSING_FAILED");
    assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(3_900);
  }

  // 07 §5
  @Test
  void uploadNeedsReconciliationWriteAndStaysInTheCallersTenant() {
    String read = apiKey(List.of("reconciliation:read"));
    String write = apiKey(List.of("reconciliation:write"));

    assertError(
        as(read)
            .multiPart("file", "d.csv", csv(1).getBytes(StandardCharsets.UTF_8), "text/csv")
            .post("/reconciliation/upload")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    String upload =
        as(write)
            .multiPart("file", "d.csv", csv(1).getBytes(StandardCharsets.UTF_8), "text/csv")
            .multiPart("source", source)
            .post("/reconciliation/upload")
            .then()
            .statusCode(200)
            .extract()
            .path("upload_id");
    assertThat(
            query(
                "SELECT DISTINCT tenant_id FROM ledger.external_transactions WHERE upload_id = '"
                    + upload
                    + "'"))
        .containsExactly(tenantId);
  }

  // --- helpers ---

  private ValidatableResponse uploadFile(String name, String content) {
    return as(master)
        .multiPart(
            "file", name, content.getBytes(StandardCharsets.UTF_8), "application/octet-stream")
        .multiPart("source", source)
        .post("/reconciliation/upload")
        .then();
  }

  private ValidatableResponse uploadUrl(String url) {
    return as(master)
        .contentType(ContentType.JSON)
        .body(Map.of("url", url, "source", source))
        .post("/reconciliation/upload")
        .then();
  }

  private static String statementUrl(String path) {
    return "http://localhost:" + statementPort() + path;
  }

  private static int statementPort() {
    return statements.getAddress().getPort();
  }

  static String csv(int rows) {
    StringBuilder b = new StringBuilder(HEADER);
    for (int i = 0; i < rows; i++) {
      b.append(i + 1)
          .append(".25,USD,ref_")
          .append(i)
          .append(",row ")
          .append(i)
          .append(",2024-01-01T10:00:00Z\n");
    }
    return b.toString();
  }

  static String jsonRow(int i) {
    return "{\"id\": \"ext_"
        + i
        + "\", \"amount\": 300, \"currency\": \"USD\", \"reference\":"
        + " \"ref_"
        + i
        + "\", \"description\": \"json row\", \"date\": \"2024-01-03T10:00:00Z\"}";
  }

  private static void reply(com.sun.net.httpserver.HttpExchange e, int status, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    e.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = e.getResponseBody()) {
      out.write(bytes);
    }
  }

  private long count() {
    return Long.parseLong(
        query("SELECT count(*) FROM ledger.external_transactions WHERE source = '" + source + "'")
            .getFirst());
  }

  private List<String> stored(String where) {
    return query(
        "SELECT id || '|' || amount || '|' || currency || '|' || reference || '|' || description"
            + " || '|' || source FROM ledger.external_transactions WHERE "
            + where);
  }

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> out = new java.util.ArrayList<>();
      while (rs.next()) {
        out.add(rs.getString(1));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "ci");
    body.put("owner", "owner_" + UUID.randomUUID());
    body.put("scopes", scopes);
    body.put("expires_at", Instant.now().plus(1, ChronoUnit.DAYS).toString());
    return as(master)
        .contentType(ContentType.JSON)
        .body(body)
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Blnk-Key", key);
  }

  private static ValidatableResponse assertError(
      ValidatableResponse response, int status, String code) {
    return response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
