package com.jblink.ledger.service;

/**
 * Whether a tenant-set outbound URL (a tenant {@code webhook_url}, a hook {@code url}) may be
 * stored (07 §10, items 7/10). The integration layer implements it with the SSRF guard: the URL is
 * an absolute http(s) URL without user info, and no address its host resolves to now is loopback,
 * link-local, private, metadata or otherwise non-public. A host that does not resolve yet is
 * accepted, because nothing can be reached through it; every send checks again and pins the
 * connection to the addresses it approved.
 */
@FunctionalInterface
public interface OutboundUrlPolicy {

  /** Whether {@code url} may be stored as an outbound target. */
  boolean allows(String url);
}
