package com.jblink.ledger.app.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.model.ReindexProgress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

/**
 * 09 §5: {@code --ledger.command=reindex [--tenant=<id>]} runs the reindex job, waits for it, and
 * fails the run (non-zero exit) unless it completed.
 */
class ReindexCommandTest {

  final List<String> runs = new ArrayList<>();
  boolean enabled = true;
  boolean started = true;
  String status = ReindexProgress.COMPLETED;

  SearchReindexService service() {
    return new SearchReindexService() {
      @Override
      public boolean enabled() {
        return enabled;
      }

      @Override
      public Start start(@Nullable String tenantId, int batchSize) {
        throw new AssertionError("the CLI waits for its job");
      }

      @Override
      public Start run(@Nullable String tenantId, int batchSize) {
        runs.add(tenantId + "/" + batchSize);
        return new Start(started, finished(status));
      }

      @Override
      public Optional<ReindexProgress> progress(@Nullable String tenantId) {
        return Optional.empty();
      }
    };
  }

  static ReindexProgress finished(String status) {
    return new ReindexProgress(
        status,
        "done",
        3,
        3,
        status.equals(ReindexProgress.FAILED) ? List.of("typesense unreachable") : List.of(),
        Instant.now(),
        Instant.now(),
        false,
        null,
        null,
        1000);
  }

  ReindexProgress reindex(Consumer<String> tenantCheck, String... args) {
    return ReindexCommandConfiguration.reindex(
        new DefaultApplicationArguments(args), service(), tenantCheck);
  }

  @Test
  void withoutATenantEveryTenantIsReindexed() {
    ReindexProgress p = reindex(t -> {}, "--ledger.command=reindex");
    assertThat(p.status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(runs).containsExactly("null/0");
  }

  @Test
  void aTenantAndBatchSizeAreHonoured() {
    List<String> checked = new ArrayList<>();
    reindex(checked::add, "--tenant=tnt_a", "--batch-size=50");
    assertThat(runs).containsExactly("tnt_a/50");
    assertThat(checked).containsExactly("tnt_a");
  }

  @Test
  void anUnknownTenantFailsBeforeRunning() {
    assertThatThrownBy(() ->
            reindex(
                t -> {
                  throw new NotFoundException("tenant not found");
                },
                "--tenant=tnt_missing"))
        .isInstanceOf(NotFoundException.class);
    assertThat(runs).isEmpty();
  }

  @Test
  void aFailedJobFailsTheCommand() {
    status = ReindexProgress.FAILED;
    assertThatThrownBy(() -> reindex(t -> {}))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("failed");
  }

  @Test
  void aRunningReindexFailsTheCommand() {
    started = false;
    status = ReindexProgress.IN_PROGRESS;
    assertThatThrownBy(() -> reindex(t -> {}))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("already running");
  }

  @Test
  void disabledSearchFailsTheCommand() {
    enabled = false;
    assertThatThrownBy(() -> reindex(t -> {}))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("ledger.search.typesense.url");
    assertThat(runs).isEmpty();
  }
}
