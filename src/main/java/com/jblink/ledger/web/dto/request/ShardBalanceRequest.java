package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balances/{id}/shard} (jledger 15, D-115.1): make an existing balance hot with {@code
 * shard_count} shards, one of 8, 16, 32, 64; absent means 32. Read as a decimal so a fractional
 * count is refused rather than truncated.
 */
public record ShardBalanceRequest(@Nullable BigDecimal shardCount) {}
