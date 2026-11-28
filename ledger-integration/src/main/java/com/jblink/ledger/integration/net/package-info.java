/**
 * Outbound HTTP. Client-supplied URLs (reconciliation uploads, tenant webhook and hook URLs) go
 * through the 07 §10 SSRF guard: host allow-listing where configured, the public-address policy,
 * and connections pinned to the addresses the guard approved ({@code PinnedHttpClient}, also behind
 * {@code RestClient} as {@code PinnedClientHttpRequestFactory}). Operator-configured services use
 * the {@code HttpClients} factory.
 */
@NullMarked
package com.jblink.ledger.integration.net;

import org.jspecify.annotations.NullMarked;
