package com.jblink.ledger.integration.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link AddressPolicy#PUBLIC_ONLY} (07 §10): IPv4 special-purpose ranges; IPv6 is deny-by-default
 * (global unicast 2000::/3 only, minus the special ranges inside it), with the IPv4 inside mapped
 * and NAT64 addresses judged by the IPv4 rules.
 */
class AddressPolicyTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0.0.0.0",
        "0.1.2.3",
        "10.0.0.1",
        "100.64.0.1",
        "100.127.255.255",
        "127.0.0.1",
        "127.0.0.2",
        "169.254.169.254",
        "172.16.0.1",
        "172.31.255.255",
        "192.0.0.8",
        "192.168.0.1",
        "198.18.0.1",
        "198.19.255.255",
        "224.0.0.1",
        "239.255.255.255",
        "240.0.0.1",
        "255.255.255.255"
      })
  void refusesSpecialIpv4(String ip) throws UnknownHostException {
    assertThat(allows(ip)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "8.8.8.8",
        "93.184.216.34",
        "100.128.0.1",
        "172.32.0.1",
        "192.0.1.1",
        "198.20.0.1"
      })
  void allowsPublicIpv4(String ip) throws UnknownHostException {
    assertThat(allows(ip)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // outside 2000::/3: refused by default
        "::",
        "::1",
        "::8.8.8.8", // ::/96 IPv4-compatible (deprecated): refused outright
        "::a00:1",
        "100::1", // discard-only 100::/64
        "fe80::1",
        "fec0::1",
        "fc00::1",
        "fd12:3456::1",
        "ff02::1",
        "ff0e::1",
        "64:ff9b:1::5db8:d822", // local-use NAT64
        "4000::1",
        "e000::1",
        // special ranges inside 2000::/3
        "2001::1", // Teredo 2001::/32
        "2001:0:4136:e378:8000:63bf:3fff:fdd2",
        "2001:2::1", // benchmarking
        "2001:10::1", // ORCHID
        "2001:20::1", // ORCHIDv2
        "2001:1ff::1", // rest of the IETF protocol block 2001::/23
        "2001:db8::1", // documentation
        "2001:db8:ffff::1",
        "2002::1", // 6to4
        "2002:5db8:d822::1",
        "2002:7f00:1::1",
        "3fff::1", // documentation 3fff::/20
        // NAT64 well-known prefix carrying non-public IPv4
        "64:ff9b::7f00:1",
        "64:ff9b::a00:1",
        "64:ff9b::a9fe:a9fe",
        "64:ff9b::c0a8:101"
      })
  void refusesNonGlobalIpv6(String ip) throws UnknownHostException {
    assertThat(allows(ip)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "2606:4700::1111",
        "2a00:1450:4001::200e",
        "2001:200::1", // just past 2001::/23
        "2001:db9::1",
        "2003::1",
        "3ffe::1",
        "64:ff9b::808:808" // NAT64 of 8.8.8.8
      })
  void allowsGlobalIpv6(String ip) throws UnknownHostException {
    assertThat(allows(ip)).isTrue();
  }

  // ::ffff:0:0/96 kept as an Inet6Address (getByName would turn it into IPv4): IPv4 rules apply.
  @Test
  void anIpv4MappedAddressIsJudgedByItsIpv4() throws UnknownHostException {
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(mapped(127, 0, 0, 1))).isFalse();
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(mapped(10, 0, 0, 1))).isFalse();
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(mapped(169, 254, 169, 254))).isFalse();
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(mapped(8, 8, 8, 8))).isTrue();
  }

  private static boolean allows(String ip) throws UnknownHostException {
    return AddressPolicy.PUBLIC_ONLY.allows(InetAddress.getByName(ip));
  }

  private static InetAddress mapped(int a, int b, int c, int d) throws UnknownHostException {
    byte[] bytes = new byte[16];
    bytes[10] = (byte) 0xff;
    bytes[11] = (byte) 0xff;
    bytes[12] = (byte) a;
    bytes[13] = (byte) b;
    bytes[14] = (byte) c;
    bytes[15] = (byte) d;
    return Inet6Address.getByAddress(null, bytes, -1);
  }
}
