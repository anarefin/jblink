package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewHook;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Hook definition rules (05 §12, 02 §2.12; Jblink {@code validateHook}): {@code name}, {@code url}
 * and {@code type} are required, {@code type} is {@code PRE_TRANSACTION} or {@code
 * POST_TRANSACTION}, {@code url} is an absolute http(s) URL, and {@code retry_count} is 0–10.
 * Defaults: {@code active=true}, {@code timeout=30} (also for a non-positive timeout, as in
 * Jblink), {@code retry_count=3}. Unlike Jblink an out-of-range retry count is refused, not
 * clamped, and the timeout is at most {@value #MAX_TIMEOUT_SECONDS} seconds.
 */
public final class HookRules {

  public static final int DEFAULT_TIMEOUT_SECONDS = 30;
  public static final int DEFAULT_RETRY_COUNT = 3;
  public static final int MAX_RETRY_COUNT = 10;

  /**
   * The longest a hook call may take: one tenant's slow hook must not hold the hook workers shared
   * by every tenant for long.
   */
  public static final int MAX_TIMEOUT_SECONDS = 60;

  /** A valid hook definition with its defaults applied. */
  public record Definition(
      String name, String url, HookType type, boolean active, int timeoutSeconds, int retryCount) {}

  private HookRules() {}

  /**
   * The definition {@code hook} describes, with its defaults.
   *
   * @throws ValidationException {@code HOOK_INVALID} naming the first offending field
   */
  public static Definition validate(NewHook hook) {
    String name = required(hook.name(), "name");
    String url = required(hook.url(), "url");
    if (!isHttpUrl(url)) {
      throw invalid("url must be an absolute http or https URL");
    }
    String typeName = required(hook.type(), "type");
    HookType type =
        HookType.parse(typeName)
            .orElseThrow(() -> invalid("type must be PRE_TRANSACTION or POST_TRANSACTION"));
    Integer retries = hook.retryCount();
    int retryCount = retries == null ? DEFAULT_RETRY_COUNT : retries;
    if (retryCount < 0 || retryCount > MAX_RETRY_COUNT) {
      throw invalid("retry_count must be between 0 and " + MAX_RETRY_COUNT);
    }
    Integer timeout = hook.timeout();
    int timeoutSeconds = timeout == null || timeout <= 0 ? DEFAULT_TIMEOUT_SECONDS : timeout;
    if (timeoutSeconds > MAX_TIMEOUT_SECONDS) {
      throw invalid("timeout must be at most " + MAX_TIMEOUT_SECONDS + " seconds");
    }
    boolean active = hook.active() == null || hook.active();
    return new Definition(name, url, type, active, timeoutSeconds, retryCount);
  }

  /** {@code seconds} clamped to 1–{@value #MAX_TIMEOUT_SECONDS}, for callers of a stored hook. */
  public static int effectiveTimeoutSeconds(int seconds) {
    return Math.clamp(seconds, 1, MAX_TIMEOUT_SECONDS);
  }

  private static String required(@Nullable String value, String field) {
    if (value == null || value.isBlank()) {
      throw invalid(field + " is required");
    }
    return value;
  }

  private static boolean isHttpUrl(String url) {
    try {
      URI uri = new URI(url);
      String scheme = uri.getScheme();
      return uri.isAbsolute()
          && scheme != null
          && (scheme.toLowerCase(Locale.ROOT).equals("http")
              || scheme.toLowerCase(Locale.ROOT).equals("https"))
          && uri.getHost() != null
          && !uri.getHost().isEmpty();
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.HOOK_INVALID, message);
  }
}
