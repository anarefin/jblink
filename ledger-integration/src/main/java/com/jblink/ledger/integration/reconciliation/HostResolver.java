package com.jblink.ledger.integration.reconciliation;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Name resolution for the SSRF guard; {@link InetAddress#getAllByName} in production. */
@FunctionalInterface
public interface HostResolver {

  /** Every address {@code host} resolves to. */
  InetAddress[] resolve(String host) throws UnknownHostException;
}
