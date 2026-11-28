package com.jblink.ledger.service;

/**
 * The external account-number generator (08 §8, Jblink {@code applyExternalAccount}; implemented in
 * {@code ledger-integration}), used only while {@link #enabled()} ({@code
 * ledger.account-number-generation.enable-auto-generation=true}).
 *
 * <p>Implementations never log the request or response body.
 */
public interface AccountNumberGenerator {

  /** A number and bank name from the generator. */
  record Generated(String accountNumber, String bankName) {

    /** Neither value echoed: an account number is customer data. */
    @Override
    public String toString() {
      return "Generated[redacted]";
    }
  }

  /** Whether auto-generation is on; when off the ledger never calls {@link #generate()}. */
  default boolean enabled() {
    return true;
  }

  /**
   * One call to the generator.
   *
   * @throws RuntimeException when the call fails, times out, answers a non-2xx status, or returns
   *     no {@code account_number} or {@code bank_name}
   */
  Generated generate();
}
