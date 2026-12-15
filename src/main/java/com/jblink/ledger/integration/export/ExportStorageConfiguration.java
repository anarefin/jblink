package com.jblink.ledger.integration.export;

import com.jblink.ledger.service.ExportStorage;
import com.jblink.ledger.service.config.ExportProperties;
import java.net.URI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The MinIO/S3 export storage from {@code ledger.export.*} (jledger 17). Without an access key the
 * SDK's default credential chain is used (environment, profile, instance role). The client connects
 * on first use, so an app that never exports needs no object store.
 */
@Configuration(proxyBeanMethods = false)
public class ExportStorageConfiguration {

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean(name = "exportS3Client")
  S3Client exportS3Client(ExportProperties properties) {
    AwsCredentialsProvider credentials =
        properties.accessKey().isBlank()
            ? DefaultCredentialsProvider.builder().build()
            : StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()));
    return S3Client.builder()
        .endpointOverride(URI.create(properties.endpoint()))
        .region(Region.of(properties.region()))
        .credentialsProvider(credentials)
        .forcePathStyle(properties.pathStyle())
        // MinIO and older S3-compatible stores do not all take the SDK's default CRC checksums.
        .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
        .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
        .build();
  }

  @Bean
  @ConditionalOnMissingBean
  ExportStorage exportStorage(S3Client exportS3Client, ExportProperties properties) {
    return new S3ExportStorage(
        exportS3Client, properties.bucket(), (int) properties.partSize().toBytes());
  }
}
