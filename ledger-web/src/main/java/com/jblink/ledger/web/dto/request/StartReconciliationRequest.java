package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /reconciliation/start} (05 §11): {@code {upload_id*, strategy*, matching_rule_ids*,
 * grouping_criteria, dry_run}}. Presence is checked by the controller and the service.
 */
public record StartReconciliationRequest(
    @Nullable String uploadId,
    @Nullable String strategy,
    @Nullable List<String> matchingRuleIds,
    @Nullable String groupingCriteria,
    @Nullable Boolean dryRun) {}
