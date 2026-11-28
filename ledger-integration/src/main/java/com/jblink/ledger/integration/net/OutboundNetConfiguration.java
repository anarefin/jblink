package com.jblink.ledger.integration.net;

import com.jblink.ledger.service.OutboundUrlPolicy;
import java.net.InetAddress;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The shared 07 §10 SSRF guard pieces: name resolution, the public-only address policy, and the
 * guard for tenant-set webhook and hook URLs, used both when a URL is stored ({@link
 * OutboundUrlPolicy}) and before every send ({@code WebhookSender}). Reconciliation uploads use the
 * same resolver and policy with their host whitelist.
 */
@Configuration(proxyBeanMethods = false)
public class OutboundNetConfiguration {

  @Bean
  HostResolver outboundHostResolver() {
    return InetAddress::getAllByName;
  }

  @Bean
  AddressPolicy outboundAddressPolicy() {
    return AddressPolicy.PUBLIC_ONLY;
  }

  @Bean
  OutboundUrlGuard tenantUrlGuard(HostResolver resolver, AddressPolicy policy) {
    return OutboundUrlGuard.anyHost(resolver, policy);
  }

  @Bean
  OutboundUrlPolicy outboundUrlPolicy(OutboundUrlGuard tenantUrlGuard) {
    return url -> {
      try {
        tenantUrlGuard.check(url);
        return true;
      } catch (OutboundUrlGuard.RejectedException e) {
        return e.reason() == OutboundUrlGuard.Reason.UNRESOLVED;
      }
    };
  }
}
