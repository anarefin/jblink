package com.jblink.ledger.integration.backup;

import com.jblink.ledger.persistence.config.AdminDataSourceProperties;
import com.jblink.ledger.service.BackupService;
import java.net.URI;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.regions.providers.DefaultAwsRegionProviderChain;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * Backup wiring (08 §9). {@code pg_dump} connects as {@code ledger_admin} with the {@code
 * ledger.datasource.admin.*} credentials (URL defaulting to {@code spring.datasource.url}). The S3
 * client exists only when {@code ledger.backup.s3.bucket} is set; its credentials come from the AWS
 * default chain unless static keys are configured.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BackupProperties.class)
public class BackupConfiguration {

  @Bean
  BackupService backupService(
      BackupProperties properties,
      AdminDataSourceProperties admin,
      Environment environment,
      Clock clock) {
    String url = admin.url();
    if (url == null || url.isBlank()) {
      url = environment.getProperty("spring.datasource.url", "");
    }
    PgConnection connection = PgConnection.fromJdbcUrl(url, admin.username(), admin.password());
    BackupProperties.S3 s3 = properties.s3();
    S3StreamUploader uploader =
        s3.enabled()
            ? new S3StreamUploader(
                client(s3), s3.bucket().trim(), (int) s3.partSize().toBytes(), s3.createBucket())
            : null;
    return new PgDumpBackupService(properties, connection, uploader, clock);
  }

  static S3Client client(BackupProperties.S3 s3) {
    S3ClientBuilder builder =
        S3Client.builder()
            .region(region(s3.region()))
            .forcePathStyle(s3.pathStyle())
            .credentialsProvider(credentials(s3));
    if (!s3.endpoint().isBlank()) {
      builder.endpointOverride(URI.create(s3.endpoint().trim()));
    }
    return builder.build();
  }

  private static AwsCredentialsProvider credentials(BackupProperties.S3 s3) {
    if (s3.staticCredentials()) {
      return StaticCredentialsProvider.create(
          AwsBasicCredentials.create(s3.accessKeyId().trim(), s3.secretAccessKey().trim()));
    }
    return DefaultCredentialsProvider.builder().build();
  }

  private static Region region(@Nullable String configured) {
    if (configured != null && !configured.isBlank()) {
      return Region.of(configured.trim());
    }
    try {
      return DefaultAwsRegionProviderChain.builder().build().getRegion();
    } catch (SdkClientException e) {
      return Region.US_EAST_1;
    }
  }
}
