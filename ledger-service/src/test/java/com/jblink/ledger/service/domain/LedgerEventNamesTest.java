package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import org.junit.jupiter.api.Test;

/** The event catalogue of 08 §1 (Jblink {@code getEventFromStatus}, {@code webhooks.go:49}). */
class LedgerEventNamesTest {

  @Test
  void eachTransactionStatusHasItsEvent() {
    assertThat(LedgerEventNames.forStatus(TransactionStatus.QUEUED))
        .isEqualTo("transaction.queued");
    assertThat(LedgerEventNames.forStatus(TransactionStatus.SCHEDULED))
        .isEqualTo("transaction.scheduled");
    assertThat(LedgerEventNames.forStatus(TransactionStatus.APPLIED))
        .isEqualTo("transaction.applied");
    assertThat(LedgerEventNames.forStatus(TransactionStatus.INFLIGHT))
        .isEqualTo("transaction.inflight");
    assertThat(LedgerEventNames.forStatus(TransactionStatus.VOID)).isEqualTo("transaction.void");
    assertThat(LedgerEventNames.forStatus(TransactionStatus.REJECTED))
        .isEqualTo("transaction.rejected");
  }

  @Test
  void aMissingStatusFallsBackToUnknown() {
    assertThat(LedgerEventNames.forStatus(null)).isEqualTo("transaction.unknown");
  }

  // TestMetadataUpdatedEventName
  @Test
  void metadataEventsAreNamedAfterTheEntity() {
    assertThat(LedgerEventNames.metadataUpdated("ledger")).isEqualTo("ledger.metadata.updated");
    assertThat(LedgerEventNames.metadataUpdated("balance")).isEqualTo("balance.metadata.updated");
    assertThat(LedgerEventNames.metadataUpdated("transaction"))
        .isEqualTo("transaction.metadata.updated");
    assertThat(LedgerEventNames.metadataUpdated("identity")).isEqualTo("identity.metadata.updated");
  }

  @Test
  void creationEventsMatchTheCatalogue() {
    assertThat(LedgerEventNames.BALANCE_CREATED).isEqualTo("balance.created");
    assertThat(LedgerEventNames.LEDGER_CREATED).isEqualTo("ledger.created");
  }
}
