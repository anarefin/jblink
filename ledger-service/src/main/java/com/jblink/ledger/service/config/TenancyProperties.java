package com.jblink.ledger.service.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code ledger.tenancy.*} (09 §1.1).
 *
 * @param bootstrap the default tenant created at first start-up
 * @param atRestEncryptionKey base64 32-byte AES key sealing tenant webhook secrets (02 §2.1); with
 *     none configured a webhook secret cannot be stored
 * @param masterKeyBcryptCost bcrypt cost for master-key hashes (07 §4.3: 10-12)
 */
@Validated
@ConfigurationProperties("ledger.tenancy")
public record TenancyProperties(
    @Valid @DefaultValue Bootstrap bootstrap,
    @Nullable String atRestEncryptionKey,
    @DefaultValue("10") @Min(4) @Max(14) int masterKeyBcryptCost) {

  /**
   * The default tenant created at first start-up.
   *
   * @param masterKey {@code JBLINK_SERVER_SECRET_KEY}: when set and no tenant exists, a default
   *     tenant is created with this master-key secret
   * @param name the default tenant's name
   */
  public record Bootstrap(@Nullable String masterKey, @DefaultValue("default") String name) {

    @Override
    public String toString() {
      return "Bootstrap[name=" + name + "]";
    }
  }

  @Override
  public String toString() {
    return "TenancyProperties[bootstrap=" + bootstrap + "]";
  }
}
