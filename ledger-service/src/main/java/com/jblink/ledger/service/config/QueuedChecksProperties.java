package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.transaction.enable-queued-checks} (09 §1.1, {@code
 * JBLINK_TRANSACTION_ENABLE_QUEUED_CHECKS}), bound apart from {@link TransactionProperties} under
 * the same prefix.
 *
 * @param enableQueuedChecks the worker's funds check also subtracts the source's other queued
 *     debits (03 §6). A tenant's {@code settings.enable_queued_checks} overrides it. The sync path
 *     always subtracts them, whatever this says (D-14)
 */
@ConfigurationProperties("ledger.transaction")
public record QueuedChecksProperties(@DefaultValue("false") boolean enableQueuedChecks) {}
