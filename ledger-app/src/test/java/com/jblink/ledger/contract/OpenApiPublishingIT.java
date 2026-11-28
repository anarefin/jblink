package com.jblink.ledger.contract;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 40 (05 API-10): the OpenAPI 3.1 document springdoc generates from the controllers, its
 * diff against the Jblink contract baseline derived from 05, and the Jblink contract fixtures (10
 * §4) against its schemas.
 *
 * <p>On every run the generated document and its comparable form are written to {@code
 * ledger-app/build/contract/}; when an API change is intended, update {@code
 * src/test/resources/contract/jblink-contract.json} (and spec 05) from {@code
 * generated-contract.json}.
 */
class OpenApiPublishingIT {

  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
          .enable(SerializationFeature.INDENT_OUTPUT)
          .build();

  static final String BASELINE = "/contract/jblink-contract.json";
  static final String FIXTURES = "/fixtures/jblink/contract/responses.json";

  static JsonNode resource(String name) throws IOException {
    try (InputStream in = OpenApiPublishingIT.class.getResourceAsStream(name)) {
      assertThat(in).as(name).isNotNull();
      return JSON.readTree(in);
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
      properties = {
        "ledger.tenancy.master-key-bcrypt-cost=4",
        // The test-only probe controller is not part of the API.
        "springdoc.paths-to-exclude=/metrics,/error,/test-probe/**"
      })
  @Import(LedgerContainersConfiguration.class)
  class Enabled {

    @LocalServerPort int port;

    JsonNode doc;

    @BeforeEach
    void fetch() throws IOException {
      String body =
          given()
              .port(port)
              .get("/v3/api-docs")
              .then()
              .statusCode(200)
              .body("openapi", startsWith("3.1"))
              .extract()
              .asString();
      doc = JSON.readTree(body);
      Path out = Path.of("build/contract");
      Files.createDirectories(out);
      Files.writeString(out.resolve("openapi.json"), JSON.writeValueAsString(doc));
      Files.writeString(
          out.resolve("generated-contract.json"),
          JSON.writeValueAsString(ApiContract.fromOpenApi(doc)));
    }

    @Test
    void isServedWithoutCredentials() {
      assertThat(doc.path("openapi").asString()).startsWith("3.1");
    }

    // 05 API-10, 10 §1: ./gradlew check fails when the controllers drift from the 05 baseline.
    @Test
    void generatedContractMatchesThe05Baseline() throws IOException {
      ApiContract baseline = JSON.treeToValue(resource(BASELINE), ApiContract.class);

      ContractDiff.Result result = ContractDiff.diff(baseline, ApiContract.fromOpenApi(doc));

      result.pending().forEach(p -> System.out.println("[contract] pending: " + p));
      result.notes().forEach(n -> System.out.println("[contract] note: " + n));
      assertThat(result.problems())
          .as(
              "OpenAPI drifted from the 05 baseline %s (generated form in"
                  + " ledger-app/build/contract/generated-contract.json)",
              BASELINE)
          .isEmpty();
    }

    // 05 API-1, §10, §12: Jblink's success codes, independent of the baseline file.
    @Test
    void keepsJblinksStatusCodeQuirks() {
      assertThat(responses("post", "/search/{collection}")).containsExactly("201", "default");
      assertThat(responses("delete", "/api-keys/{id}")).containsExactly("204", "default");
      assertThat(responses("post", "/ledgers")).containsExactly("201", "default");
      assertThat(responses("post", "/transactions")).contains("201", "200");
      assertThat(doc.path("paths").properties())
          .allSatisfy(
              p -> assertThat(p.getKey()).doesNotStartWith("/v1/").doesNotStartWith("/api/"));
    }

    // 05 API-2..API-5, §6.2.
    @Test
    void schemasUseSnakeCaseExactNumbersUtcTimestampsAndJblinkOmitempty() {
      JsonNode txn = schema("TransactionResponse");
      assertThat(names(txn.path("properties")))
          .contains("transaction_id", "precise_amount", "parent_transaction", "meta_data")
          .allSatisfy(n -> assertThat(n).matches("[a-z0-9_]+"));
      assertThat(ApiContract.type(txn.path("properties").path("precise_amount")))
          .isEqualTo("integer");
      assertThat(ApiContract.type(txn.path("properties").path("amount"))).isEqualTo("number");
      assertThat(ApiContract.type(txn.path("properties").path("created_at")))
          .isEqualTo("string:date-time");
      assertThat(values(txn.path("required")))
          .contains("amount", "transaction_id", "reference", "status", "created_at")
          .doesNotContain("precise_amount", "source", "description", "meta_data");

      JsonNode balance = schema("BalanceResponse");
      assertThat(ApiContract.type(balance.path("properties").path("balance"))).isEqualTo("integer");
      assertThat(values(balance.path("required")))
          .contains("identity_id", "balance", "ledger_id")
          .doesNotContain("indicator", "allocation_strategy");
    }

    // 05 API-6, API-7, 06 §1.
    @Test
    void declaresBothCredentialsPublicPathsAndTheErrorEnvelope() {
      JsonNode schemes = doc.path("components").path("securitySchemes");
      assertThat(schemes.path("X-Jblink-Key").path("type").asString()).isEqualTo("apiKey");
      assertThat(schemes.path("X-Jblink-Key").path("in").asString()).isEqualTo("header");
      assertThat(schemes.path("X-Jblink-Key").path("name").asString()).isEqualTo("X-Jblink-Key");
      assertThat(schemes.path("BearerJWT").path("scheme").asString()).isEqualTo("bearer");
      assertThat(schemes.path("BearerJWT").path("bearerFormat").asString()).isEqualTo("JWT");
      assertThat(doc.path("security").toString()).contains("X-Jblink-Key").contains("BearerJWT");

      assertThat(op("get", "/").path("security").isEmpty()).isTrue();
      assertThat(op("get", "/").has("security")).isTrue();
      assertThat(op("get", "/health").path("security").isArray()).isTrue();
      assertThat(op("get", "/health").path("security").isEmpty()).isTrue();
      assertThat(op("get", "/ledgers").has("security")).isFalse();

      JsonNode envelope = schema("ErrorResponse").path("properties");
      assertThat(names(envelope)).contains("error", "errors", "error_detail");
      assertThat(names(schema("ErrorDetail").path("properties")))
          .contains("code", "message", "details");
      assertThat(errorRef("post", "/ledgers")).endsWith("/ErrorResponse");
      assertThat(errorRef("post", "/hooks")).endsWith("/BareErrorResponse");
    }

    // 07 §1: the platform-admin surface is not Jblink's.
    @Test
    void tagsNonJblinkPathsAsExtensions() {
      for (Map.Entry<String, JsonNode> path : doc.path("paths").properties()) {
        for (Map.Entry<String, JsonNode> op : path.getValue().properties()) {
          boolean extension = values(op.getValue().path("tags")).contains("extension");
          assertThat(extension)
              .as("%s %s", op.getKey(), path.getKey())
              .isEqualTo(path.getKey().startsWith("/admin/"));
        }
      }
    }

    // 09 §2: no PII, keys or secrets in examples.
    @Test
    void examplesHoldNoPiiKeysOrSecrets() {
      List<String> examples = new ArrayList<>();
      collectExamples(doc, examples);
      Pattern secret =
          Pattern.compile(
              "(?i)mk_[a-z0-9]|api_key_|bearer\\s+\\S|eyJ[a-zA-Z0-9]|[\\w.+-]+@[\\w-]+\\.\\w+"
                  + "|\\+?\\d[\\d -]{8,}\\d|secret|password");
      assertThat(examples).noneMatch(e -> secret.matcher(e).find());
    }

    // 10 §4: the hand-written Jblink fixtures fit the published schemas.
    @Test
    void jblinkContractFixturesMatchThePublishedSchemas() throws IOException {
      SchemaCheck check = new SchemaCheck(doc);
      JsonNode fixtures = resource(FIXTURES);
      assertThat(fixtures.size()).isGreaterThan(5);
      for (JsonNode fixture : fixtures) {
        JsonNode schema =
            check.responseSchema(
                fixture.path("operation").asString(), fixture.path("status").asString());
        assertThat(check.problems(schema, fixture.path("body")))
            .as(fixture.path("name").asString())
            .isEmpty();
      }
    }

    // 10 §4 (ticket 40): the fixture check catches a renamed field.
    @Test
    void aFixtureWithARenamedFieldFails() throws IOException {
      SchemaCheck check = new SchemaCheck(doc);
      JsonNode fixture = resource(FIXTURES).get(0);
      tools.jackson.databind.node.ObjectNode body =
          (tools.jackson.databind.node.ObjectNode) fixture.path("body").deepCopy();
      body.set("ledger_name", body.remove("name"));

      assertThat(
              check.problems(
                  check.responseSchema(
                      fixture.path("operation").asString(), fixture.path("status").asString()),
                  body))
          .anySatisfy(p -> assertThat(p).contains("$.name").contains("required"))
          .anySatisfy(p -> assertThat(p).contains("$.ledger_name").contains("not a property"));
    }

    private JsonNode op(String method, String path) {
      JsonNode op = doc.path("paths").path(path).path(method);
      assertThat(op.isMissingNode()).as("%s %s", method, path).isFalse();
      return op;
    }

    private List<String> responses(String method, String path) {
      return names(op(method, path).path("responses"));
    }

    private String errorRef(String method, String path) {
      return op(method, path)
          .path("responses")
          .path("default")
          .path("content")
          .path("application/json")
          .path("schema")
          .path("$ref")
          .asString();
    }

    private JsonNode schema(String name) {
      JsonNode schema = doc.path("components").path("schemas").path(name);
      assertThat(schema.isMissingNode()).as(name).isFalse();
      return schema;
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
      properties = "ledger.tenancy.master-key-bcrypt-cost=4")
  @ActiveProfiles("prod")
  @Import(LedgerContainersConfiguration.class)
  class DisabledInProd {

    @LocalServerPort int port;

    @Test
    void answers404() {
      given().port(port).get("/v3/api-docs").then().statusCode(404);
    }
  }

  static List<String> names(JsonNode object) {
    List<String> names = new ArrayList<>();
    object.properties().forEach(e -> names.add(e.getKey()));
    return names;
  }

  static List<String> values(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(v -> values.add(v.asString()));
    return values;
  }

  static void collectExamples(JsonNode node, List<String> into) {
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> field : node.properties()) {
        if (field.getKey().equals("example") || field.getKey().equals("examples")) {
          into.add(field.getValue().toString());
        } else {
          collectExamples(field.getValue(), into);
        }
      }
    } else if (node.isArray()) {
      node.forEach(child -> collectExamples(child, into));
    }
  }
}
