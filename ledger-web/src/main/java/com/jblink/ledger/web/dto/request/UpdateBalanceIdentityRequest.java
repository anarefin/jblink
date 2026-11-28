package com.jblink.ledger.web.dto.request;

import org.jspecify.annotations.Nullable;

/**
 * {@code PUT /balances/{id}/identity} (05 §3; Jblink {@code model.UpdateBalanceIdentity}). A
 * missing or blank {@code identity_id} is refused by the controller.
 */
public record UpdateBalanceIdentityRequest(@Nullable String identityId) {}
