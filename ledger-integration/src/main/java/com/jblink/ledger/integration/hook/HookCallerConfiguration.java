package com.jblink.ledger.integration.hook;

import com.jblink.ledger.integration.webhook.WebhookSender;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The hook HTTP caller (ticket 27), sharing the webhook sender's client and signer. */
@Configuration(proxyBeanMethods = false)
public class HookCallerConfiguration {

  @Bean
  HookCaller hookCaller(WebhookSender sender) {
    return new HookCaller(sender);
  }
}
