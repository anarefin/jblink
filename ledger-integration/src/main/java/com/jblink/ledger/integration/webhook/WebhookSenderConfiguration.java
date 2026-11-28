package com.jblink.ledger.integration.webhook;

import com.jblink.ledger.integration.net.OutboundUrlGuard;
import com.jblink.ledger.service.config.WebhookProperties;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The webhook HTTP sender (ticket 26). It uses Boot's {@code RestClient.Builder} when there is one,
 * so deliveries get the client observation (the webhook HTTP span, 09 §2), and sends through the
 * tenant-URL SSRF guard (07 §10).
 */
@Configuration(proxyBeanMethods = false)
public class WebhookSenderConfiguration {

  @Bean
  WebhookSender webhookSender(
      ObjectProvider<RestClient.Builder> builders,
      WebhookProperties properties,
      Clock clock,
      OutboundUrlGuard tenantUrlGuard) {
    return new WebhookSender(
        builders.getIfAvailable(RestClient::builder), properties, clock, tenantUrlGuard);
  }
}
