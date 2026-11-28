package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /identities/{id}/tokenize} (a non-empty list) and {@code POST
 * /identities/{id}/detokenize} (an empty or absent list means every tokenized field), 05 §7.
 */
public record IdentityFieldsRequest(@Nullable List<String> fields) {}
