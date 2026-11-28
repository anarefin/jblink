package com.jblink.ledger.integration.reconciliation;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/** Which resolved addresses an upload URL may reach (07 §10). */
@FunctionalInterface
public interface AddressPolicy {

  /** Whether a connection to {@code address} is allowed. */
  boolean allows(InetAddress address);

  /**
   * Public unicast only: refuses the unspecified, loopback, private (RFC 1918), link-local (incl.
   * 169.254.169.254 cloud metadata), carrier-grade NAT (100.64/10), multicast and broadcast IPv4
   * ranges, and the IPv6 unspecified, loopback, link-local, site-local, unique-local (fc00::/7),
   * multicast and IPv4-mapped forms of any of those.
   */
  AddressPolicy PUBLIC_ONLY =
      address -> {
        if (address.isAnyLocalAddress()
            || address.isLoopbackAddress()
            || address.isLinkLocalAddress()
            || address.isSiteLocalAddress()
            || address.isMulticastAddress()) {
          return false;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
          int first = b[0] & 0xff;
          int second = b[1] & 0xff;
          boolean carrierNat = first == 100 && second >= 64 && second < 128;
          boolean thisNetwork = first == 0;
          boolean broadcast = (b[0] & b[1] & b[2] & b[3]) == (byte) 0xff;
          return !carrierNat && !thisNetwork && !broadcast;
        }
        if (address instanceof Inet6Address) {
          boolean uniqueLocal = (b[0] & 0xfe) == 0xfc;
          boolean mapped = isMappedOrCompatible(b);
          return !uniqueLocal && !mapped;
        }
        return false;
      };

  /** {@code ::ffff:a.b.c.d} and {@code ::a.b.c.d}: refused, whatever IPv4 address they carry. */
  private static boolean isMappedOrCompatible(byte[] b) {
    for (int i = 0; i < 10; i++) {
      if (b[i] != 0) {
        return false;
      }
    }
    return (b[10] == (byte) 0xff && b[11] == (byte) 0xff) || (b[10] == 0 && b[11] == 0);
  }
}
