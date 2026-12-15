package com.jblink.ledger.service.model;

/**
 * One entry of a split's {@code sources} or {@code destinations} (01 §3.4). Absent strings are
 * {@code ""}, as in Jblink.
 *
 * @param distribution {@code "NN%"}, a decimal fixed amount in major units, or {@code "left"}
 * @param preciseDistribution a fixed amount in minor units, or {@code "left"}
 * @param transactionId the id of the leg built for {@code identifier}; {@code ""} on input, and on
 *     output for an identifier that got no leg
 */
public record Distribution(
    String identifier, String distribution, String preciseDistribution, String transactionId) {

  public Distribution withTransactionId(String id) {
    return new Distribution(identifier, distribution, preciseDistribution, id);
  }
}
