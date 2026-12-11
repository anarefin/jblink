package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/exports} (jledger 17): export one tenant's {@code kinds} for its business
 * dates {@code from..to} (ISO dates, both included, in the tenant's timezone).
 *
 * @param tenant the tenant to export
 * @param kinds {@code transactions} and/or {@code balance_snapshots}; absent means both
 */
public record CreateExportRequest(
    @Nullable String tenant,
    @Nullable String from,
    @Nullable String to,
    @Nullable List<String> kinds) {}
