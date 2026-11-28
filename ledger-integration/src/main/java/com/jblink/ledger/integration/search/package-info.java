/**
 * Typesense search (08 §4, 05 §10, 07 §3): the collection schemas and their start-up migration, the
 * {@code INDEX} outbox dispatcher onto {@code ledger:q:index}, the batch indexer that re-reads
 * Postgres under the task's tenant, and the tenant-scoped search behind {@link
 * com.jblink.ledger.service.SearchService}.
 */
@NullMarked
package com.jblink.ledger.integration.search;

import org.jspecify.annotations.NullMarked;
