package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 06 over HTTP against PostgreSQL (05 §2, §13; 02 §2.2; 07 §5). Ports Jblink {@code
 * api/ledger_api_test.go}, {@code ledger_test.go} and {@code database/ledger_test.go}, and proves
 * the filter DSL's whitelist and parameter binding end to end (10 §4).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + LedgersIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class LedgersIT {

  static final String PLATFORM_KEY = "platform-it-key-ledgers-0123";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  @LocalServerPort int port;

  String master;

  @BeforeEach
  void tenant() {
    master = newTenant();
  }

  // api TestCreateLedger: Valid Ledger; ledger_test TestCreateLedger; database
  // TestCreateLedger_Success
  @Test
  void createLedgerReturns201WithAServerIdAndUtcTimestamp() {
    Instant before = Instant.now().minusSeconds(5);
    ValidatableResponse created =
        create(Map.of("name", "USD Ledger", "meta_data", Map.of("region", "eu", "tier", 2)))
            .statusCode(201)
            .body("ledger_id", matchesPattern("ldg_" + UUID_V7))
            .body("name", equalTo("USD Ledger"))
            .body("created_at", matchesPattern(".*Z"))
            .body("meta_data.region", equalTo("eu"))
            .body("meta_data.tier", equalTo(2));
    String id = created.extract().path("ledger_id");
    assertThat(Instant.parse(created.extract().<String>path("created_at"))).isAfter(before);

    // api TestGetLedger; database TestGetLedgerByID_Success
    as(master)
        .get("/ledgers/" + id)
        .then()
        .statusCode(200)
        .body("ledger_id", equalTo(id))
        .body("name", equalTo("USD Ledger"))
        .body("meta_data.region", equalTo("eu"));
  }

  @Test
  void aLedgerWithoutMetaDataHasAnEmptyObject() {
    create(Map.of("name", "plain")).statusCode(201).body("meta_data", equalTo(Map.of()));
  }

  // api TestCreateLedger: Empty Name
  @Test
  void aMissingOrBlankNameIs400WithTheLegacyErrorsKey() {
    for (Map<String, Object> body : List.<Map<String, Object>>of(Map.of(), Map.of("name", " "))) {
      create(body)
          .statusCode(400)
          .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"))
          .body("errors.name", notNullValue())
          .body("$", not(hasKey("error")));
    }
  }

  // database TestGetLedgerByID_NotFound; ledger_test TestGetLedgerByID
  @Test
  void anUnknownLedgerIs404() {
    assertError(as(master).get("/ledgers/ldg_nonexistent").then(), 404, "LGR_NOT_FOUND");
  }

  // api TestUpdateLedger: Valid update; database TestUpdateLedger_Success; ledger_test
  // TestUpdateLedger
  @Test
  void putChangesOnlyTheName() {
    String id = createdId("before", Map.of("k", "v"));

    as(master)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "after", "meta_data", Map.of("k", "changed")))
        .put("/ledgers/" + id)
        .then()
        .statusCode(200)
        .body("ledger_id", equalTo(id))
        .body("name", equalTo("after"))
        .body("meta_data.k", equalTo("v"));
    as(master).get("/ledgers/" + id).then().body("name", equalTo("after"));
  }

  // api TestUpdateLedger: Invalid JSON / Empty name / Nonexistent ledger; TestUpdateLedgerNotFound
  @Test
  void putRefusesBadBodiesAndUnknownLedgers() {
    String id = createdId("x", Map.of());
    as(master)
        .contentType(ContentType.JSON)
        .body("not json")
        .put("/ledgers/" + id)
        .then()
        .statusCode(400);
    as(master)
        .contentType(ContentType.JSON)
        .body(Map.of("name", ""))
        .put("/ledgers/" + id)
        .then()
        .statusCode(400)
        .body("errors.name", notNullValue());
    assertError(
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "y"))
            .put("/ledgers/ldg_nonexistent")
            .then(),
        404,
        "LGR_NOT_FOUND");
  }

  // 02 §2.2, ID-3
  @Test
  void theGeneralLedgerIsPresentedAndAddressedAsGeneralLedgerIdPerTenant() {
    String other = newTenant();
    String mine = createdId("mine", Map.of());

    for (String key : List.of(master, other)) {
      as(key)
          .get("/ledgers/general_ledger_id")
          .then()
          .statusCode(200)
          .body("ledger_id", equalTo("general_ledger_id"))
          .body("name", equalTo("General Ledger"));
      as(key)
          .get("/ledgers?ledger_id_eq=general_ledger_id")
          .then()
          .statusCode(200)
          .body("ledger_id", contains("general_ledger_id"));
      filter(
              key,
              Map.of(
                  "filters", List.of(filt("ledger_id", "in", null, List.of("general_ledger_id")))))
          .statusCode(200)
          .body("ledger_id", contains("general_ledger_id"));
    }
    as(master)
        .get("/ledgers")
        .then()
        .body("ledger_id", containsInAnyOrder(mine, "general_ledger_id"));
    as(other).get("/ledgers").then().body("ledger_id", contains("general_ledger_id"));
    assertError(as(other).get("/ledgers/" + mine).then(), 404, "LGR_NOT_FOUND");

    as(master)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "Renamed GL"))
        .put("/ledgers/general_ledger_id")
        .then()
        .statusCode(200)
        .body("ledger_id", equalTo("general_ledger_id"));
    as(other).get("/ledgers/general_ledger_id").then().body("name", equalTo("General Ledger"));
  }

  // api TestGetAllLedgers: Default pagination; database TestGetAllLedgers_Success
  @Test
  void listPagesWithLimitDefaultTenAndOffsetNewestFirst() {
    List<String> ids = IntStream.range(0, 11).mapToObj(i -> createdId("l" + i, Map.of())).toList();

    as(master)
        .get("/ledgers")
        .then()
        .statusCode(200)
        .body("$", hasSize(10))
        .body("[0].ledger_id", equalTo(ids.getLast()));
    as(master)
        .get("/ledgers?limit=2&offset=1")
        .then()
        .body("ledger_id", contains(ids.get(9), ids.get(8)));
    as(master).get("/ledgers?limit=100").then().body("$", hasSize(12));
  }

  // api TestGetAllLedgers: Invalid limit / Invalid offset; database TestGetAllLedgers_InvalidLimit
  @Test
  void listRefusesBadPagination() {
    for (String query : List.of("limit=abc", "limit=0", "limit=101", "offset=-1", "offset=x")) {
      assertError(as(master).get("/ledgers?" + query).then(), 400, "GEN_VALIDATION_ERROR");
    }
  }

  // api TestGetAllLedgers: Query param filter
  @Test
  void listAppliesQueryFilters() {
    String usd = createdId("USD Ledger", Map.of("region", "eu", "score", 7));
    String eur = createdId("EUR Ledger", Map.of("region", "us", "score", 12));

    as(master).get("/ledgers?name_eq=USD Ledger").then().body("ledger_id", contains(usd));
    as(master)
        .queryParam("name_ne", "USD Ledger")
        .queryParam("name_ilike", "%r ledger%")
        .get("/ledgers")
        .then()
        .body("ledger_id", contains(eur));
    as(master)
        .get("/ledgers?name_in=USD Ledger,EUR Ledger")
        .then()
        .body("ledger_id", containsInAnyOrder(usd, eur));
    as(master)
        .queryParam("name_like", "EUR%")
        .get("/ledgers")
        .then()
        .body("ledger_id", contains(eur));
    as(master).get("/ledgers?meta_data.region_eq=us").then().body("ledger_id", contains(eur));
    as(master).get("/ledgers?meta_data.score_gt=10").then().body("ledger_id", contains(eur));
    as(master).get("/ledgers?meta_data.score_between=5|8").then().body("ledger_id", contains(usd));
    as(master)
        .get("/ledgers?meta_data.region_isnull=true")
        .then()
        .body("ledger_id", contains("general_ledger_id"));
    as(master)
        .get("/ledgers?name_eq=USD Ledger&logical_operator=or&meta_data.region_eq=us")
        .then()
        .body("ledger_id", containsInAnyOrder(usd, eur));
    String today = Instant.now().truncatedTo(ChronoUnit.DAYS).toString().substring(0, 10);
    as(master)
        .get("/ledgers?created_at_eq=" + today + "&limit=100")
        .then()
        .body("ledger_id", hasItem(usd));
    as(master).get("/ledgers?created_at_lt=2000-01-01").then().body("$", hasSize(0));
    String from = Instant.now().minus(1, ChronoUnit.HOURS).toString();
    String to = Instant.now().plus(1, ChronoUnit.HOURS).toString();
    as(master)
        .get("/ledgers?created_at_between=" + from + "|" + to)
        .then()
        .body("ledger_id", hasItem(eur));
  }

  // api TestGetAllLedgers: Malformed filter operator; 05 §13.1 limits
  @Test
  void listRefusesMalformedFiltersListingEveryProblem() {
    listProblem("name_eq=x&logical_operator=xor", "logical_operator");
    listProblem("name_badop=x", "name_badop");
    listProblem("colour_eq=red", "colour");
    listProblem("name_eq=" + "x".repeat(1001), "name_eq");
    listProblem("name_between=a", "name_between");
    StringBuilder many = new StringBuilder();
    IntStream.range(0, 21).forEach(i -> many.append("meta_data.k").append(i).append("_eq=v&"));
    as(master)
        .get("/ledgers?" + many)
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"))
        .body("errors.message", hasItem("exceeded maximum number of filters (20)"))
        .body("error_detail.details.message", hasItem("exceeded maximum number of filters (20)"));
  }

  @Test
  void listIgnoresReservedParameters() {
    as(master)
        .get(
            "/ledgers?page=2&per_page=5&sort=x&order=y&order_by=z&include=a&with_queued=true"
                + "&from_source=true&timestamp=1&owner=o&type=t")
        .then()
        .statusCode(200)
        .body("ledger_id", contains("general_ledger_id"));
  }

  // api TestFilterLedgers: Filter by name eq / Include count
  @Test
  void filterReturnsABareArrayOrDataWithTotalCount() {
    String id = createdId("needle", Map.of());
    createdId("hay", Map.of());

    filter(master, Map.of("filters", List.of(filt("name", "eq", "needle", null))))
        .statusCode(200)
        .body("ledger_id", contains(id));
    filter(
            master,
            Map.of("filters", List.of(filt("name", "eq", "needle", null)), "include_count", true))
        .statusCode(200)
        .body("data.ledger_id", contains(id))
        .body("total_count", equalTo(1));
    filter(master, Map.of("filters", List.of(), "include_count", true, "limit", 1))
        .body("data", hasSize(1))
        .body("total_count", equalTo(3));
  }

  @Test
  void filterCombinesWithOrSortsAndPages() {
    String a = createdId("alpha", Map.of("score", 3));
    String b = createdId("bravo", Map.of("score", 30));
    String c = createdId("charlie", Map.of("score", 300));

    Map<String, Object> body = new LinkedHashMap<>();
    body.put(
        "filters",
        List.of(filt("name", "eq", "alpha", null), filt("meta_data.score", "gte", 300, null)));
    body.put("logical_operator", "or");
    body.put("sort_by", "name");
    body.put("sort_order", "asc");
    filter(master, body).statusCode(200).body("ledger_id", contains(a, c));

    filter(
            master,
            Map.of(
                "filters",
                List.of(filt("meta_data.score", "between", null, List.of(1, 100))),
                "sort_by",
                "name",
                "sort_order",
                "desc"))
        .body("ledger_id", contains(b, a));
    filter(
            master,
            Map.of(
                "filters",
                List.of(filt("name", "in", null, List.of("alpha", "bravo", "charlie"))),
                "sort_by",
                "name",
                "sort_order",
                "asc",
                "limit",
                1,
                "offset",
                1))
        .body("ledger_id", contains(b));
    filter(master, Map.of("filters", List.of(filt("name", "isnotnull", null, null))))
        .body("ledger_id", contains(c, b, a, "general_ledger_id"));
  }

  // api TestFilterLedgers: Malformed JSON / Invalid logical operator / Invalid filter operator /
  // Oversized limit / Negative limit
  @Test
  void filterRefusesBadRequests() {
    as(master)
        .contentType(ContentType.JSON)
        .body("{bad json")
        .post("/ledgers/filter")
        .then()
        .statusCode(400);
    for (Map<String, Object> body :
        List.<Map<String, Object>>of(
            Map.of("filters", List.of(filt("name", "eq", "x", null)), "logical_operator", "xor"),
            Map.of("filters", List.of(filt("name", "badop", "x", null))),
            Map.of("filters", List.of(), "limit", 500),
            Map.of("filters", List.of(), "limit", -1),
            Map.of("filters", List.of(filt("colour", "eq", "x", null))),
            Map.of("filters", List.of(), "sort_by", "colour"))) {
      assertError(filter(master, body), 400, "GEN_VALIDATION_ERROR");
    }
  }

  // api TestFilterLedgers: Zero limit uses default page size
  @Test
  void aZeroLimitUsesTheDefaultPageSizeOfTwenty() {
    IntStream.range(0, 21).forEach(i -> createdId("bulk" + i, Map.of()));

    filter(master, Map.of("filters", List.of(), "limit", 0)).statusCode(200).body("$", hasSize(20));
  }

  // 07 §5
  @Test
  void aReadKeyMayFilterAndListButNotCreate() {
    String key = apiKey(List.of("ledgers:read"));

    filter(key, Map.of("filters", List.of())).statusCode(200);
    as(key).get("/ledgers").then().statusCode(200);
    as(key).get("/ledgers/general_ledger_id").then().statusCode(200);
    assertError(
        as(key).contentType(ContentType.JSON).body(Map.of("name", "n")).post("/ledgers").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        as(key)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "n"))
            .put("/ledgers/general_ledger_id")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  // 10 §4: SQL injection
  @Test
  void hostileFieldsAndKeysAreRefusedAndHostileValuesMatchLiterally() {
    String hostile = "x' OR '1'='1'; DROP TABLE ledger.ledgers; --";
    String id = createdId(hostile, Map.of("note", hostile));
    createdId("bystander", Map.of());

    filter(master, Map.of("filters", List.of(filt("name", "eq", hostile, null))))
        .statusCode(200)
        .body("ledger_id", contains(id));
    as(master)
        .queryParam("name_eq", hostile)
        .get("/ledgers")
        .then()
        .body("ledger_id", contains(id));
    filter(master, Map.of("filters", List.of(filt("meta_data.note", "eq", hostile, null))))
        .body("ledger_id", contains(id));
    filter(master, Map.of("filters", List.of(filt("name", "eq", "x' OR '1'='1", null))))
        .body("$", hasSize(0));

    for (String field :
        List.of(
            "name = name OR 1=1 --",
            "name; DROP TABLE ledger.ledgers",
            "meta_data.x') OR 1=1 --",
            "meta_data.a'b")) {
      assertError(
          filter(master, Map.of("filters", List.of(filt(field, "eq", "v", null)))),
          400,
          "GEN_VALIDATION_ERROR");
    }
    as(master)
        .queryParam("meta_data.a'b_eq", "v")
        .get("/ledgers")
        .then()
        .statusCode(400)
        .body("errors", hasSize(1));
    as(master).get("/ledgers").then().statusCode(200).body("ledger_id", everyItem(notNullValue()));
  }

  private void listProblem(String query, String param) {
    as(master)
        .urlEncodingEnabled(true)
        .get("/ledgers?" + query)
        .then()
        .statusCode(400)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"))
        .body("errors.param", hasItem(param))
        .body("error_detail.details.param", hasItem(param));
  }

  private String newTenant() {
    return given()
        .port(port)
        .header("X-Platform-Key", PLATFORM_KEY)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "ledgers-" + UUID.randomUUID()))
        .post("/admin/tenants")
        .then()
        .statusCode(201)
        .extract()
        .path("master_key");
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

  private ValidatableResponse create(Map<String, Object> body) {
    return as(master).contentType(ContentType.JSON).body(body).post("/ledgers").then();
  }

  private String createdId(String name, Map<String, Object> metaData) {
    return create(Map.of("name", name, "meta_data", metaData))
        .statusCode(201)
        .extract()
        .path("ledger_id");
  }

  private ValidatableResponse filter(String key, Map<String, Object> body) {
    return as(key).contentType(ContentType.JSON).body(body).post("/ledgers/filter").then();
  }

  private static Map<String, Object> filt(
      String field, String operator, @Nullable Object value, @Nullable List<?> values) {
    Map<String, Object> f = new HashMap<>();
    f.put("field", field);
    f.put("operator", operator);
    if (value != null) {
      f.put("value", value);
    }
    if (values != null) {
      f.put("values", values);
    }
    return f;
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
