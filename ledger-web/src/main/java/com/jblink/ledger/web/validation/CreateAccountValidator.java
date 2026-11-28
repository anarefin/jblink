package com.jblink.ledger.web.validation;

import com.jblink.ledger.web.dto.request.CreateAccountRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.jspecify.annotations.Nullable;

/**
 * Checks {@link ValidCreateAccount} with Jblink's messages ({@code api/model/model.go:382}):
 * without a {@code balance_id} the ledger, identity and currency are required; with one, a {@code
 * ledger_id} or {@code currency} is refused. Blank counts as absent, as in Jblink.
 */
public class CreateAccountValidator
    implements ConstraintValidator<ValidCreateAccount, CreateAccountRequest> {

  @Override
  public boolean isValid(
      @Nullable CreateAccountRequest request, ConstraintValidatorContext context) {
    if (request == null) {
      return true;
    }
    context.disableDefaultConstraintViolation();
    boolean valid = true;
    boolean hasBalance = present(request.balanceId());
    if (!hasBalance) {
      if (!present(request.ledgerId())) {
        valid =
            reject(context, "ledgerId", "Ledger ID is required when Balance ID is not provided");
      }
      if (!present(request.identityId())) {
        valid =
            reject(
                context, "identityId", "Identity ID is required when Balance ID is not provided");
      }
      if (!present(request.currency())) {
        valid = reject(context, "currency", "currency is required when Balance ID is not provided");
      }
    } else {
      if (present(request.ledgerId())) {
        valid =
            reject(context, "ledgerId", "either LedgerId or BalanceId must be provided, not both");
      }
      if (present(request.currency())) {
        valid =
            reject(context, "currency", "either Currency or BalanceId must be provided, not both");
      }
    }
    return valid;
  }

  private static boolean present(@Nullable String value) {
    return value != null && !value.isBlank();
  }

  private static boolean reject(ConstraintValidatorContext context, String field, String message) {
    context
        .buildConstraintViolationWithTemplate(message)
        .addPropertyNode(field)
        .addConstraintViolation();
    return false;
  }
}
