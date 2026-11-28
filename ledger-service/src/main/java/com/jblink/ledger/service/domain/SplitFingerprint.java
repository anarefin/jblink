package com.jblink.ledger.service.domain;

import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewSplitTransaction;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The {@link RequestFingerprint} of a split request (03 §3.1): the split lists are fingerprinted as
 * sent, in request order, each entry as {@code {identifier, distribution, precise_distribution}}
 * with an absent value as {@code null}; the absent list is {@code null}.
 */
public final class SplitFingerprint {

  private SplitFingerprint() {}

  public static byte[] of(NewSplitTransaction request, BigInteger preciseAmount, long precision) {
    return RequestFingerprint.of(
        request.transaction(),
        preciseAmount,
        precision,
        entries(request.sources()),
        entries(request.destinations()));
  }

  private static @Nullable List<Map<String, @Nullable Object>> entries(List<Distribution> list) {
    if (list.isEmpty()) {
      return null;
    }
    return list.stream().map(SplitFingerprint::entry).toList();
  }

  private static Map<String, @Nullable Object> entry(Distribution d) {
    Map<String, @Nullable Object> m = new LinkedHashMap<>();
    m.put("identifier", d.identifier());
    m.put("distribution", d.distribution().isEmpty() ? null : d.distribution());
    m.put(
        "precise_distribution", d.preciseDistribution().isEmpty() ? null : d.preciseDistribution());
    return m;
  }
}
