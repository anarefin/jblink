package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The sync-versus-queued ordering test (10 §4 concurrency row, phase 2 exit criterion; D-14, TE-4,
 * TE-5, CG-4): queued debits are accepted first, then many concurrent {@code skip_queue} debits
 * race on the same source while the partition worker drains the queue. No queued debit fails
 * because of a later sync debit, sync debits get exactly the funds the queued ones did not claim,
 * and the balance never goes below zero. API and worker run in one process; the context is closed
 * afterwards so its worker does not consume other test classes' streams.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SyncVersusQueuedConcurrencyIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-wait-timeout=500ms",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=d14-it",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.queue.worker.visibility-timeout=2s",
      "spring.datasource.hikari.maximum-pool-size=16"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class SyncVersusQueuedConcurrencyIT {

  static final String PLATFORM_KEY = "platform-it-key-d14-0123456789ab";
  static final int QUEUED = 20;
  static final int SYNC = 40;

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
  }

  // 100.00 funded; 20 queued debits of 2.50 claim 50.00; 40 racing sync debits of 2.50 can take
  // only the other 50.00, so exactly 20 of them succeed and every queued debit is applied.
  @Test
  @Timeout(value = 3, unit = TimeUnit.MINUTES)
  void queuedDebitsAcceptedFirstAreNeverStarvedByConcurrentSyncDebits() throws Exception {
    String src = balance();
    String dst = balance();
    assertThat(post(transfer("@World", src, true)).statusCode()).isEqualTo(201);
    List<String> queuedReferences = new ArrayList<>();
    for (int i = 0; i < QUEUED; i++) {
      Map<String, Object> body = transfer(src, dst, false);
      body.put("amount", 2.50);
      body.put("skip_queue", false);
      assertThat(post(body).statusCode()).isEqualTo(201);
      queuedReferences.add((String) body.get("reference"));
    }

    List<Integer> statuses = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> futures = new ArrayList<>();
      for (int i = 0; i < SYNC; i++) {
        futures.add(
            pool.submit(() -> {
              Map<String, Object> body = transfer(src, dst, false);
              body.put("amount", 2.50);
              return retryingWhileLocked(body);
            }));
      }
      for (Future<Integer> f : futures) {
        statuses.add(f.get());
      }
    }

    assertThat(statuses).containsOnly(201, 400);
    assertThat(statuses.stream().filter(s -> s == 201)).hasSize(SYNC - QUEUED);
    for (String reference : queuedReferences) {
      Response copy =
          await()
              .atMost(Duration.ofSeconds(60))
              .until(
                  () ->
                      as().get("/transactions/reference/" + reference + "_q")
                          .then()
                          .extract()
                          .response(),
                  r -> r.statusCode() == 200);
      assertThat(copy.<String>path("status")).isEqualTo("APPLIED");
    }
    assertThat(balanceOf(src)).isZero();
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(10000));
  }

  private int retryingWhileLocked(Map<String, Object> body) throws InterruptedException {
    while (true) {
      Response r = post(body);
      if (r.statusCode() != 423) {
        if (r.statusCode() == 400) {
          assertThat(r.<String>path("error_detail.code")).isEqualTo("TXN_INSUFFICIENT_FUNDS");
        }
        return r.statusCode();
      }
      Thread.sleep(20);
    }
  }

  private Response post(Map<String, Object> body) {
    return as().body(body).post("/transactions");
  }

  private static Map<String, Object> transfer(String source, String destination, boolean world) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 100);
    body.put("precision", 100);
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "d14");
    body.put("currency", "USD");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", world);
    body.put("skip_queue", true);
    return body;
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private BigInteger balanceOf(String id) {
    return new BigInteger(
        as().get("/balances/" + id)
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("balance"));
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
