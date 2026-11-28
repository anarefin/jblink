package com.jblink.ledger.integration.hook;

import com.jblink.ledger.integration.webhook.WebhookSender;
import com.jblink.ledger.service.HookTransport;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link HookTransport} over the webhook sender (ticket 26): the same signed POST ({@code
 * X-Blnk-Signature}, {@code X-Blnk-Timestamp}) with the hook's headers, within the hook's own
 * {@code timeout}. A call succeeds when the answer is 2xx and its JSON body ({@code {success,
 * message, data}}, Blnk {@code HookResponse}) holds {@code "success": true}; anything else is a
 * failure the caller may retry. The answer never changes the transaction (D-12).
 */
public class HookCaller implements HookTransport {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final WebhookSender sender;

  public HookCaller(WebhookSender sender) {
    this.sender = sender;
  }

  @Override
  public Result call(
      String url,
      String body,
      @Nullable String secret,
      Map<String, String> headers,
      Duration timeout) {
    WebhookSender.Answer answer = sender.post(url, body, secret, headers, timeout);
    boolean success = answer.status() >= 200 && answer.status() < 300 && saysSuccess(answer.body());
    return new Result(answer.status(), success);
  }

  private static boolean saysSuccess(String body) {
    if (body.isBlank()) {
      return false;
    }
    try {
      JsonNode node = JSON.readTree(body);
      JsonNode success = node.get("success");
      return success != null && success.isBoolean() && success.booleanValue();
    } catch (JacksonException e) {
      return false;
    }
  }
}
