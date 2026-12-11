package com.jblink.ledger.service.config;

import com.jblink.ledger.service.domain.TenantTimezone;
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
 * @param masterKeyBcryptCost bcrypt cost for master-key hashes (07 §4.3: 10-12)
 */
@Validated
@ConfigurationProperties("ledger.tenancy")
public record TenancyProperties(
    @Valid @DefaultValue Bootstrap bootstrap,
    @DefaultValue("10") @Min(4) @Max(14) int masterKeyBcryptCost) {

  /**
   * The default tenant created at first start-up.
   *
   * @param masterKey {@code JBLINK_SERVER_SECRET_KEY}: when set and no tenant exists, a default
   *     tenant is created with this master-key secret
   * @param name the default tenant's name ({@code JBLINK_DEFAULT_TENANT_NAME})
   * @param timezone the default tenant's IANA zone ID ({@code JBLINK_DEFAULT_TENANT_TIMEZONE},
   *     jledger 09); an invalid one fails start-up
   */
  public record Bootstrap(
      @Nullable String masterKey,
      @DefaultValue("default") String name,
      @DefaultValue(TenantTimezone.DEFAULT) String timezone) {

    public Bootstrap {
      if (name.isBlank()) {
        throw new IllegalArgumentException("ledger.tenancy.bootstrap.name must not be blank");
      }
      if (!TenantTimezone.isValid(timezone)) {
        throw new IllegalArgumentException(
            "ledger.tenancy.bootstrap.timezone must be an IANA zone ID such as Asia/Dhaka");
      }
    }

    @Override
    public String toString() {
      return "Bootstrap[name=" + name + ", timezone=" + timezone + "]";
    }
  }

  @Override
  public String toString() {
    return "TenancyProperties[bootstrap=" + bootstrap + "]";
  }
}
