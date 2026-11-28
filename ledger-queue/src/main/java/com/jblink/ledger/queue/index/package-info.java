/**
 * Search indexing over Redis (08 §4; ticket 33): the {@code INDEX} outbox dispatcher onto {@code
 * ledger:q:index} and the batch indexing workers, which call the {@code SearchIndexing} port that
 * ledger-integration implements over Typesense.
 */
@NullMarked
package com.jblink.ledger.queue.index;

import org.jspecify.annotations.NullMarked;
