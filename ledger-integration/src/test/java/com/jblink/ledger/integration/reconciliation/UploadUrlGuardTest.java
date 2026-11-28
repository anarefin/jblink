package com.jblink.ledger.integration.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The 07 §10 SSRF guard (10 §4 security): whitelist, private-address and redirect-hop checks, with
 * DNS answered by a stub so names can resolve to internal addresses.
 */
class UploadUrlGuardTest {

  static final Map<String, List<String>> DNS =
      Map.of(
          "files.example.com", List.of("93.184.216.34"),
          "loopback.example.com", List.of("127.0.0.1"),
          "ten.example.com", List.of("10.1.2.3"),
          "metadata.example.com", List.of("169.254.169.254"),
          "mixed.example.com", List.of("93.184.216.34", "192.168.1.10"),
          "v6.example.com", List.of("::1"),
          "ula.example.com", List.of("fd00::1"),
          "mapped.example.com", List.of("::ffff:127.0.0.1"));

  static final HostResolver STUB =
      host -> {
        List<String> ips = DNS.get(host);
        if (ips == null) {
          throw new UnknownHostException(host);
        }
        InetAddress[] out = new InetAddress[ips.size()];
        for (int i = 0; i < out.length; i++) {
          out[i] = InetAddress.getByName(ips.get(i));
        }
        return out;
      };

  final UploadUrlGuard guard =
      new UploadUrlGuard(
          List.of(
              "FILES.example.com",
              "loopback.example.com",
              "ten.example.com",
              "metadata.example.com",
              "mixed.example.com",
              "v6.example.com",
              "ula.example.com",
              "mapped.example.com",
              "missing.example.com",
              "127.0.0.1"),
          STUB,
          AddressPolicy.PUBLIC_ONLY);

  @Test
  void aWhitelistedPublicHostIsAllowedCaseInsensitively() {
    assertThat(guard.check("https://Files.Example.com/statements/jan.csv"))
        .isEqualTo(URI.create("https://Files.Example.com/statements/jan.csv"));
    assertThat(guard.check("http://files.example.com:8080/x")).hasPort(8080);
  }

  @Test
  void aHostOutsideTheWhitelistIsRefused() {
    assertRefused(() -> guard.check("https://evil.example.com/x.csv"));
    assertRefused(() -> guard.check("https://sub.files.example.com/x.csv"));
  }

  @Test
  void anEmptyWhitelistDeniesEverything() {
    UploadUrlGuard none = new UploadUrlGuard(List.of(), STUB, AddressPolicy.PUBLIC_ONLY);
    assertRefused(() -> none.check("https://files.example.com/x.csv"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "loopback.example.com",
        "ten.example.com",
        "metadata.example.com",
        "mixed.example.com",
        "v6.example.com",
        "ula.example.com",
        "mapped.example.com",
        "127.0.0.1",
        "missing.example.com"
      })
  void aWhitelistedNameResolvingToAPrivateLoopbackOrLinkLocalAddressIsRefused(String host) {
    assertRefused(() -> guard.check("http://" + host + "/x.csv"));
  }

  @Test
  void aRedirectHopIsCheckedTheSameWay() {
    URI from = guard.check("https://files.example.com/a.csv");
    assertThat(guard.checkRedirect(from, "/b.csv"))
        .isEqualTo(URI.create("https://files.example.com/b.csv"));
    assertRefused(() -> guard.checkRedirect(from, "http://ten.example.com/x"));
    assertRefused(() -> guard.checkRedirect(from, "http://169.254.169.254/latest/meta-data"));
    assertRefused(() -> guard.checkRedirect(from, "http://evil.example.com/"));
    assertThatThrownBy(() -> guard.checkRedirect(from, "gopher://files.example.com/"))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.RECON_UPLOAD_HOST_NOT_ALLOWED));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ftp://files.example.com/x.csv",
        "file:///etc/passwd",
        "not a url",
        "http://",
        "//files.example.com/x",
        "http://user:pw@files.example.com/x",
        ""
      })
  void aMalformedUrlIsUrlInvalid(String url) {
    assertThatThrownBy(() -> guard.check(url))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.RECON_UPLOAD_URL_INVALID));
  }

  @Test
  void thePublicOnlyPolicyKnowsTheSpecialRanges() throws UnknownHostException {
    for (String ip :
        List.of(
            "0.0.0.0",
            "127.0.0.2",
            "10.0.0.1",
            "172.16.0.1",
            "192.168.0.1",
            "169.254.1.1",
            "100.64.0.1",
            "224.0.0.1",
            "255.255.255.255",
            "::",
            "::1",
            "fe80::1",
            "fc00::1",
            "::ffff:10.0.0.1")) {
      assertThat(AddressPolicy.PUBLIC_ONLY.allows(InetAddress.getByName(ip))).as(ip).isFalse();
    }
    for (String ip : List.of("93.184.216.34", "8.8.8.8", "2606:4700::1111")) {
      assertThat(AddressPolicy.PUBLIC_ONLY.allows(InetAddress.getByName(ip))).as(ip).isTrue();
    }
  }

  private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.RECON_UPLOAD_HOST_NOT_ALLOWED);
              assertThat(e.getMessage()).isEqualTo("upload host not allowed");
            });
  }
}
