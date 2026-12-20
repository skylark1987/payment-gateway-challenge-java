package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Composite validator with two layers, in order:
 *
 * <ol>
 *   <li>Schema constraints from the OpenAPI contract, enforced by the bean-validation annotations
 *       on the generated {@link PostPaymentRequest} ({@code @NotNull}, {@code @Pattern},
 *       {@code @Min}, {@code @Max}). This is the only place field shape/format is checked; it also
 *       guards the business rules against null wrapper types.</li>
 *   <li>Business rules a schema cannot express: expiry is in the future and currency is in the
 *       acquirer's supported set.</li>
 * </ol>
 *
 * <p>Violations are mapped back to the stable messages the API already published, so introducing
 * bean validation does not change the error contract. Keeping the messages here (rather than on
 * the rule classes) means the schema layer owns the shape errors and the business rules own only
 * the decisions. Spring injects all {@link PaymentValidationRule} beans already sorted by
 * {@code @Order}; the composite walks them fail-fast. Copying the list makes the rule set immutable
 * after startup.
 */
@Component
public class PaymentRequestValidator {

  private static final List<String> FIELD_ORDER =
      List.of("cardNumber", "expiryMonth", "expiryYear", "currency", "amount", "cvv");

  // Stable API messages. They live here because the schema constraints that trigger them are
  // generated from the spec, not declared on these rule classes any more.
  private static final String CARD_NUMBER_ERROR =
      "Card number must contain 14 to 19 numeric characters";
  private static final String EXPIRY_MONTH_ERROR = "Expiry month must be between 1 and 12";
  private static final String EXPIRY_YEAR_ERROR = "Expiry year is required";
  private static final String CURRENCY_FORMAT_ERROR = "Currency must be a 3-letter ISO currency code";
  private static final String AMOUNT_ERROR =
      "Amount must be a positive integer in the minor currency unit";
  private static final String CVV_ERROR = "CVV must contain 3 or 4 numeric characters";

  private static final Map<String, String> SCHEMA_MESSAGES = Map.of(
      "cardNumber", CARD_NUMBER_ERROR,
      "expiryMonth", EXPIRY_MONTH_ERROR,
      "expiryYear", EXPIRY_YEAR_ERROR,
      "currency", CURRENCY_FORMAT_ERROR,
      "amount", AMOUNT_ERROR,
      "cvv", CVV_ERROR);

  private final Validator beanValidator;
  private final List<PaymentValidationRule> rules;

  public PaymentRequestValidator(Validator beanValidator, List<PaymentValidationRule> rules) {
    this.beanValidator = beanValidator;
    this.rules = List.copyOf(rules);
  }

  public Optional<String> validate(PostPaymentRequest request) {
    if (request == null) {
      return Optional.of("Payment request is required");
    }
    Optional<String> schemaError = firstSchemaError(beanValidator.validate(request));
    if (schemaError.isPresent()) {
      return schemaError;
    }
    for (PaymentValidationRule rule : rules) {
      Optional<String> error = rule.validate(request);
      if (error.isPresent()) {
        return error;
      }
    }
    return Optional.empty();
  }

  /** Returns the first schema violation in the published field order, using the stable message. */
  private Optional<String> firstSchemaError(
      Set<ConstraintViolation<PostPaymentRequest>> violations) {
    if (violations.isEmpty()) {
      return Optional.empty();
    }
    for (String field : FIELD_ORDER) {
      if (violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals(field))) {
        return Optional.of(SCHEMA_MESSAGES.getOrDefault(field, "Invalid payment request"));
      }
    }
    return Optional.of("Invalid payment request");
  }
}
