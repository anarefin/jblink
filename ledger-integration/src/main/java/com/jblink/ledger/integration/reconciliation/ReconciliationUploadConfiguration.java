package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.integration.net.AddressPolicy;
import com.jblink.ledger.integration.net.HostResolver;
import com.jblink.ledger.service.ReconciliationUploadService;
import java.net.InetAddress;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Reconciliation URL uploads (ticket 35, 07 §10). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReconciliationUploadProperties.class)
public class ReconciliationUploadConfiguration {

  @Bean
  HostResolver uploadHostResolver() {
    return InetAddress::getAllByName;
  }

  @Bean
  AddressPolicy uploadAddressPolicy() {
    return AddressPolicy.PUBLIC_ONLY;
  }

  @Bean
  ReconciliationUrlUploads reconciliationUrlUploads(
      ReconciliationUploadProperties properties,
      HostResolver resolver,
      AddressPolicy policy,
      ReconciliationUploadService uploads) {
    UploadUrlGuard guard = new UploadUrlGuard(properties.uploadDomainWhitelist(), resolver, policy);
    StatementDownloader downloader =
        new StatementDownloader(
            guard, properties.uploadUrlTimeout(), properties.maxDownloadSize().toBytes());
    return new ReconciliationUrlUploads(downloader, uploads);
  }
}
