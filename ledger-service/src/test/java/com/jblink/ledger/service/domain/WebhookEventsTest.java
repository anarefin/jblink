package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import org.junit.jupiter.api.Test;

/** The event catalogue of 08 §1 (Jblink {@code getEventFromStatus}, {@code webhooks.go:49}). */
class WebhookEventsTest {

  @Test
  void eachTransactionStatusHasItsEvent() {
    assertThat(WebhookEvents.forStatus(TransactionStatus.QUEUED)).isEqualTo("transaction.queued");
    assertThat(WebhookEvents.forStatus(TransactionStatus.SCHEDULED))
        .isEqualTo("transaction.scheduled");
    assertThat(WebhookEvents.forStatus(TransactionStatus.APPLIED)).isEqualTo("transaction.applied");
    assertThat(WebhookEvents.forStatus(TransactionStatus.INFLIGHT))
        .isEqualTo("transaction.inflight");
    assertThat(WebhookEvents.forStatus(TransactionStatus.VOID)).isEqualTo("transaction.void");
    assertThat(WebhookEvents.forStatus(TransactionStatus.REJECTED))
        .isEqualTo("transaction.rejected");
  }

  @Test
  void aMissingStatusFallsBackToUnknown() {
    assertThat(WebhookEvents.forStatus(null)).isEqualTo("transaction.unknown");
  }

  // TestMetadataUpdatedEventName
  @Test
  void metadataEventsAreNamedAfterTheEntity() {
    assertThat(WebhookEvents.metadataUpdated("ledger")).isEqualTo("ledger.metadata.updated");
    assertThat(WebhookEvents.metadataUpdated("balance")).isEqualTo("balance.metadata.updated");
    assertThat(WebhookEvents.metadataUpdated("transaction"))
        .isEqualTo("transaction.metadata.updated");
    assertThat(WebhookEvents.metadataUpdated("identity")).isEqualTo("identity.metadata.updated");
  }

  @Test
  void creationEventsMatchTheCatalogue() {
    assertThat(WebhookEvents.BALANCE_CREATED).isEqualTo("balance.created");
    assertThat(WebhookEvents.LEDGER_CREATED).isEqualTo("ledger.created");
  }
}
