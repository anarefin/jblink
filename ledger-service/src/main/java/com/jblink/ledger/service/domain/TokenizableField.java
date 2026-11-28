package com.jblink.ledger.service.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The identity fields that can be tokenized (01 §3.6, 07 §8) and the server-owned {@code
 * meta_data.tokenized_fields} record of which ones are. Names are the snake_case API names;
 * Jblink's camelCase ({@code firstName}) and struct names ({@code FirstName}) are accepted as
 * aliases. Tokenized fields are stored as {@code {"first_name": true, ...}}, Jblink's map shape.
 */
public enum TokenizableField {
  FIRST_NAME,
  LAST_NAME,
  OTHER_NAMES,
  EMAIL_ADDRESS,
  PHONE_NUMBER,
  STREET,
  POST_CODE;

  /** The {@code meta_data} key, owned by tokenization: clients can neither set nor clear it. */
  public static final String META_KEY = "tokenized_fields";

  /** The snake_case API name, such as {@code first_name}. */
  public String apiName() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** The field a request names, ignoring case and underscores; empty if not tokenizable. */
  public static Optional<TokenizableField> parse(String name) {
    String folded = fold(name);
    for (TokenizableField f : values()) {
      if (fold(f.name()).equals(folded)) {
        return Optional.of(f);
      }
    }
    return Optional.empty();
  }

  private static String fold(String name) {
    return name.replace("_", "").toLowerCase(Locale.ROOT);
  }

  /**
   * The fields {@code metaData} records as tokenized. Reads Jblink's map shape and, defensively, a
   * list; unknown names are ignored.
   */
  public static Set<TokenizableField> tokenized(Map<String, Object> metaData) {
    Set<TokenizableField> out = new TreeSet<>();
    Object raw = metaData.get(META_KEY);
    if (raw instanceof Map<?, ?> map) {
      map.forEach((k, v) -> {
        if (Boolean.TRUE.equals(v) && k != null) {
          parse(String.valueOf(k)).ifPresent(out::add);
        }
      });
    } else if (raw instanceof Collection<?> list) {
      list.forEach(k -> {
        if (k != null) {
          parse(String.valueOf(k)).ifPresent(out::add);
        }
      });
    }
    return out;
  }

  /** A copy of {@code metaData} recording exactly {@code fields} as tokenized. */
  public static Map<String, Object> withTokenized(
      Map<String, Object> metaData, Collection<TokenizableField> fields) {
    Map<String, Object> out = new LinkedHashMap<>(metaData);
    Map<String, Object> record = new LinkedHashMap<>();
    new TreeSet<>(fields).forEach(f -> record.put(f.apiName(), true));
    if (record.isEmpty()) {
      out.remove(META_KEY);
    } else {
      out.put(META_KEY, record);
    }
    return out;
  }

  /** A copy of a client's {@code meta_data} without the server-owned key. */
  public static Map<String, Object> clientOwned(Map<String, Object> metaData) {
    Map<String, Object> out = new LinkedHashMap<>(metaData);
    out.remove(META_KEY);
    return out;
  }
}
