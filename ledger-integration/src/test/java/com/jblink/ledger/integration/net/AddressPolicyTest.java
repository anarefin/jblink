package com.jblink.ledger.integration.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link AddressPolicy#PUBLIC_ONLY} (07 §10): special-purpose ranges, IPv4 embedded in IPv6. */
class AddressPolicyTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0.0.0.0",
        "127.0.0.2",
        "10.0.0.1",
        "172.16.0.1",
        "192.168.0.1",
        "169.254.169.254",
        "100.64.0.1",
        "192.0.0.8",
        "198.18.0.1",
        "198.19.255.255",
        "224.0.0.1",
        "240.0.0.1",
        "255.255.255.255",
        "::",
        "::1",
        "fe80::1",
        "fec0::1",
        "fc00::1",
        "fd12::1",
        "ff02::1",
        "::ffff:10.0.0.1",
        "::10.0.0.1",
        // NAT64 well-known prefix carrying a private / loopback / metadata IPv4
        "64:ff9b::7f00:1",
        "64:ff9b::a00:1",
        "64:ff9b::a9fe:a9fe",
        // local-use NAT64 (64:ff9b:1::/48): refused outright
        "64:ff9b:1::5db8:d822",
        // 6to4 carrying a private / loopback IPv4
        "2002:7f00:1::1",
        "2002:a00:1::",
        "2002:c0a8:101::1",
        // Teredo (2001:0::/32): refused outright
        "2001:0:4136:e378:8000:63bf:3fff:fdd2",
        "2001::1"
      })
  void refusesNonPublicAddresses(String ip) throws UnknownHostException {
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(InetAddress.getByName(ip))).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "93.184.216.34",
        "8.8.8.8",
        "198.20.0.1",
        "192.0.1.1",
        "2606:4700::1111",
        "64:ff9b::5db8:d822",
        "2002:5db8:d822::1",
        "2001:db9::1"
      })
  void allowsPublicAddresses(String ip) throws UnknownHostException {
    assertThat(AddressPolicy.PUBLIC_ONLY.allows(InetAddress.getByName(ip))).isTrue();
  }
}
