package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/exports} (jledger 17): export the ledger's {@code kinds} for the business
 * dates {@code from..to} (ISO dates, both included, in the ledger's timezone).
 *
 * @param kinds {@code transactions} and/or {@code balance_snapshots}; absent means both
 */
public record CreateExportRequest(
    @Nullable String from, @Nullable String to, @Nullable List<String> kinds) {}
