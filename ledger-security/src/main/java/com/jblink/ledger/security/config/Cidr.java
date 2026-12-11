package com.jblink.ledger.security.config;

import java.net.InetAddress;

/**
 * An IPv4 or IPv6 network in CIDR notation ({@code 172.30.0.0/24}, {@code ::1/128}); a bare address
 * is a single host. Parsing and matching take IP literals only and never resolve a host name.
 */
public final class Cidr {

  private static final java.util.regex.Pattern DOTTED_QUAD =
      java.util.regex.Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

  /** The network address bytes (4 or 16). */
  private final byte[] network;

  /** The prefix length in bits. */
  private final int prefix;

  /** The notation as configured. */
  private final String text;

  private Cidr(byte[] network, int prefix, String text) {
    this.network = network;
    this.prefix = prefix;
    this.text = text;
  }

  /**
   * Parses {@code notation}.
   *
   * @throws IllegalArgumentException when it is not an IP literal with a prefix in range
   */
  public static Cidr parse(String notation) {
    String trimmed = notation.strip();
    int slash = trimmed.indexOf('/');
    String address = slash < 0 ? trimmed : trimmed.substring(0, slash);
    byte[] bytes = literal(address);
    if (bytes == null) {
      throw new IllegalArgumentException("not an IP address: '" + notation + "'");
    }
    int max = bytes.length * 8;
    int prefix = max;
    if (slash >= 0) {
      String bits = trimmed.substring(slash + 1);
      if (bits.isEmpty() || !bits.chars().allMatch(Character::isDigit) || bits.length() > 3) {
        throw new IllegalArgumentException("bad prefix length in '" + notation + "'");
      }
      prefix = Integer.parseInt(bits);
      if (prefix > max) {
        throw new IllegalArgumentException("prefix length over " + max + " in '" + notation + "'");
      }
    }
    return new Cidr(bytes, prefix, trimmed);
  }

  /** Whether the IP literal {@code address} is inside this network; never for a host name. */
  public boolean contains(String address) {
    byte[] candidate = literal(address);
    if (candidate == null || candidate.length != network.length) {
      return false;
    }
    int full = prefix / 8;
    for (int i = 0; i < full; i++) {
      if (candidate[i] != network[i]) {
        return false;
      }
    }
    int rest = prefix % 8;
    if (rest == 0) {
      return true;
    }
    int mask = (0xff << (8 - rest)) & 0xff;
    return (candidate[full] & mask) == (network[full] & mask);
  }

  /**
   * The bytes of an IP literal, or {@code null}. An IPv4-mapped IPv6 address comes back as IPv4.
   */
  private static byte @org.jspecify.annotations.Nullable [] literal(String address) {
    String value = address.strip();
    if (value.startsWith("[") && value.endsWith("]")) {
      value = value.substring(1, value.length() - 1);
    }
    if (value.isEmpty()) {
      return null;
    }
    // Only the dotted quad: no shorthand such as "10" for 0.0.0.10.
    if (value.indexOf(':') < 0 && !DOTTED_QUAD.matcher(value).matches()) {
      return null;
    }
    try {
      return InetAddress.ofLiteral(value).getAddress();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  @Override
  public boolean equals(@org.jspecify.annotations.Nullable Object other) {
    return other instanceof Cidr c && text.equals(c.text);
  }

  @Override
  public int hashCode() {
    return text.hashCode();
  }

  @Override
  public String toString() {
    return text;
  }
}
