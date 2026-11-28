package com.jblink.ledger.integration.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/**
 * Which resolved addresses an outbound request may reach (07 §10). Shared by every server-side
 * fetch of a client-supplied URL: reconciliation uploads now, webhook and hook URLs later.
 */
@FunctionalInterface
public interface AddressPolicy {

  /** Whether a connection to {@code address} is allowed. */
  boolean allows(InetAddress address);

  /**
   * Public unicast only.
   *
   * <p>IPv4 refused: 0/8, 10/8, 100.64/10 (CGNAT), 127/8, 169.254/16 (incl. cloud metadata),
   * 172.16/12, 192.0.0/24 (IETF protocol assignments), 192.168/16, 198.18/15 (benchmarking), 224/4
   * (multicast) and 240/4 (reserved, incl. broadcast).
   *
   * <p>IPv6 refused: unspecified, loopback, link-local, site-local, unique-local (fc00::/7),
   * multicast, IPv4-mapped and IPv4-compatible forms, local-use NAT64 (64:ff9b:1::/48) and Teredo
   * (2001:0::/32). The IPv4 address embedded in NAT64 (64:ff9b::/96) and 6to4 (2002::/16) addresses
   * is extracted and judged by the IPv4 rules.
   */
  AddressPolicy PUBLIC_ONLY = AddressPolicy::isPublic;

  private static boolean isPublic(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) {
      return false;
    }
    byte[] b = address.getAddress();
    if (address instanceof Inet4Address) {
      return isPublicIpv4(b);
    }
    if (address instanceof Inet6Address) {
      return isPublicIpv6(b);
    }
    return false;
  }

  private static boolean isPublicIpv4(byte[] b) {
    int a = b[0] & 0xff;
    int s = b[1] & 0xff;
    int t = b[2] & 0xff;
    return !(a == 0
        || a == 10
        || a == 127
        || (a == 100 && s >= 64 && s < 128)
        || (a == 169 && s == 254)
        || (a == 172 && s >= 16 && s < 32)
        || (a == 192 && s == 0 && t == 0)
        || (a == 192 && s == 168)
        || (a == 198 && (s == 18 || s == 19))
        || a >= 224);
  }

  private static boolean isPublicIpv6(byte[] b) {
    int w0 = word(b, 0);
    int w1 = word(b, 1);
    if ((b[0] & 0xfe) == 0xfc) {
      return false; // unique local fc00::/7
    }
    if (allZero(b, 0, 10)) {
      return false; // ::/80 holds the IPv4-mapped (::ffff:a.b.c.d) and -compatible forms
    }
    if (w0 == 0x2001 && w1 == 0) {
      return false; // Teredo 2001:0::/32
    }
    if (w0 == 0x0064 && w1 == 0xff9b) {
      if (word(b, 2) == 1) {
        return false; // local-use NAT64 64:ff9b:1::/48
      }
      if (allZero(b, 4, 12)) {
        return isPublicIpv4(slice(b, 12)); // NAT64 well-known prefix 64:ff9b::/96
      }
      return false; // anything else under 64:ff9b::/32 is not routable
    }
    if (w0 == 0x2002) {
      return isPublicIpv4(slice(b, 2)); // 6to4 2002:a.b.c.d::/48
    }
    return true;
  }

  private static int word(byte[] b, int index) {
    return ((b[2 * index] & 0xff) << 8) | (b[2 * index + 1] & 0xff);
  }

  private static boolean allZero(byte[] b, int from, int to) {
    for (int i = from; i < to; i++) {
      if (b[i] != 0) {
        return false;
      }
    }
    return true;
  }

  private static byte[] slice(byte[] b, int from) {
    byte[] v4 = new byte[4];
    System.arraycopy(b, from, v4, 0, 4);
    return v4;
  }
}
