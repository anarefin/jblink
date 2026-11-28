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
   * <p>IPv6 is deny-by-default: only global unicast 2000::/3 is allowed, minus the IETF protocol
   * block 2001::/23 (Teredo, benchmarking, ORCHID), documentation (2001:db8::/32, 3fff::/20) and
   * 6to4 (2002::/16). The IPv4 address inside an IPv4-mapped (::ffff:0:0/96) or NAT64
   * (64:ff9b::/96) address is judged by the IPv4 rules; everything else outside 2000::/3 (::/96,
   * local-use NAT64, unique-local, link-local, multicast, …) is refused.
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

  /**
   * Deny by default: only global unicast 2000::/3, minus the special ranges inside it. The IPv4
   * inside ::ffff:0:0/96 (mapped) and 64:ff9b::/96 (NAT64) is judged by the IPv4 rules.
   */
  private static boolean isPublicIpv6(byte[] b) {
    int w0 = word(b, 0);
    int w1 = word(b, 1);
    if (allZero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
      return isPublicIpv4(slice(b, 12)); // IPv4-mapped ::ffff:a.b.c.d
    }
    if (w0 == 0x0064 && w1 == 0xff9b && allZero(b, 4, 12)) {
      return isPublicIpv4(slice(b, 12)); // NAT64 well-known prefix 64:ff9b::/96
    }
    if ((b[0] & 0xe0) != 0x20) {
      return false; // outside global unicast 2000::/3 (::/96, fc00::/7, fe80::/10, ff00::/8, …)
    }
    if (w0 == 0x2001 && w1 < 0x0200) {
      return false; // IETF protocol assignments 2001::/23: Teredo, benchmarking, ORCHID, …
    }
    if (w0 == 0x2001 && w1 == 0x0db8) {
      return false; // documentation 2001:db8::/32
    }
    if (w0 == 0x2002) {
      return false; // 6to4 2002::/16
    }
    if (w0 == 0x3fff && (w1 & 0xf000) == 0) {
      return false; // documentation 3fff::/20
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
