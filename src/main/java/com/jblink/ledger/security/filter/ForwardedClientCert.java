package com.jblink.ledger.security.filter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Reads Envoy's {@code X-Forwarded-Client-Cert} (XFCC) header. The header holds one element per
 * proxy hop, separated by commas; each element is {@code Key=Value} pairs separated by semicolons
 * ({@code By}, {@code Hash}, {@code Cert}, {@code Subject}, {@code URI}, {@code DNS} ...). A value
 * may be double-quoted, and then may contain commas, semicolons, equals signs and {@code
 * \"}-escaped quotes. Keys are case-insensitive.
 *
 * <p>Only the last element counts: it is the one our own sidecar appended for the hop into the
 * ledger, and with {@code SANITIZE_SET} it is the only one. Its {@code URI} (the certificate's URI
 * SAN) must be the caller's SPIFFE ID. Anything malformed (an unterminated quote, a pair without
 * {@code =}, text after a closing quote, an empty element, or {@code URI} given twice) yields no
 * identity: fail closed.
 */
final class ForwardedClientCert {

  static final String HEADER = "X-Forwarded-Client-Cert";

  private ForwardedClientCert() {}

  /** The {@code URI} value of the last element, unquoted; empty when malformed or absent. */
  static Optional<String> lastUri(@Nullable String header) {
    if (header == null || header.isBlank()) {
      return Optional.empty();
    }
    List<String> elements = split(header, ',');
    if (elements == null || elements.isEmpty()) {
      return Optional.empty();
    }
    String last = elements.getLast();
    List<String> pairs = split(last, ';');
    if (pairs == null) {
      return Optional.empty();
    }
    String uri = null;
    for (String pair : pairs) {
      int eq = pair.indexOf('=');
      if (eq <= 0) {
        return Optional.empty();
      }
      String key = pair.substring(0, eq).strip().toLowerCase(Locale.ROOT);
      String value = unquote(pair.substring(eq + 1).strip());
      if (value == null) {
        return Optional.empty();
      }
      if (key.equals("uri")) {
        if (uri != null) {
          return Optional.empty();
        }
        uri = value;
      }
    }
    return uri == null || uri.isEmpty() ? Optional.empty() : Optional.of(uri);
  }

  /**
   * Splits {@code text} on {@code separator} outside double quotes; {@code null} when a quote is
   * left open or a part is empty.
   */
  private static @Nullable List<String> split(String text, char separator) {
    List<String> parts = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    boolean quoted = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted && c == '\\' && i + 1 < text.length()) {
        current.append(c).append(text.charAt(++i));
        continue;
      }
      if (c == '"') {
        quoted = !quoted;
      } else if (c == separator && !quoted) {
        if (current.toString().isBlank()) {
          return null;
        }
        parts.add(current.toString().strip());
        current.setLength(0);
        continue;
      }
      current.append(c);
    }
    if (quoted || current.toString().isBlank()) {
      return null;
    }
    parts.add(current.toString().strip());
    return parts;
  }

  /**
   * A bare value as is (it may not contain a quote), or a quoted one with {@code \x} unescaped to
   * {@code x}; {@code null} when malformed.
   */
  private static @Nullable String unquote(String value) {
    if (!value.startsWith("\"")) {
      return value.indexOf('"') >= 0 ? null : value;
    }
    if (value.length() < 2 || !value.endsWith("\"")) {
      return null;
    }
    StringBuilder out = new StringBuilder();
    for (int i = 1; i < value.length() - 1; i++) {
      char c = value.charAt(i);
      if (c == '\\') {
        if (i + 1 >= value.length() - 1) {
          return null;
        }
        out.append(value.charAt(++i));
      } else if (c == '"') {
        return null;
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }
}
