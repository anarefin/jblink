package com.jblink.ledger.integration.net;

import java.net.InetAddress;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The shared 07 §10 SSRF guard pieces: name resolution and the public-only address policy.
 * Reconciliation uploads use them with their host whitelist. (Client webhook and hook URLs, which
 * used to be guarded here too, went with jledger ticket 03.)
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
}
