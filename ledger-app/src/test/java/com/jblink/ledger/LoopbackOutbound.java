package com.jblink.ledger;

import com.jblink.ledger.integration.net.AddressPolicy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Lets an integration test send webhooks, hooks and URL uploads to a receiver on loopback
 * (WireMock, a JDK server). Production keeps {@link AddressPolicy#PUBLIC_ONLY} (07 §10).
 */
@TestConfiguration(proxyBeanMethods = false)
public class LoopbackOutbound {

  @Bean
  @Primary
  AddressPolicy loopbackOrPublic() {
    return address -> address.isLoopbackAddress() || AddressPolicy.PUBLIC_ONLY.allows(address);
  }
}
