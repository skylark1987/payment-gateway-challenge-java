package com.checkout.payment.gateway.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Guards the OpenAPI contract that drives model generation. The spec is the source of truth, so
 * these assertions catch accidental edits that would change the wire format or validation rules.
 */
class OpenApiSpecificationTest {

  @Test
  void declaresBothPaymentEndpoints() {
    Map<String, Object> specification = loadSpecification();
    assertThat(specification.get("openapi")).isEqualTo("3.0.3");

    Map<String, Object> paths = asMap(specification.get("paths"));
    assertThat(paths).containsKeys("/payment", "/payment/{id}");
    assertThat(asMap(paths.get("/payment"))).containsKey("post");
    assertThat(asMap(paths.get("/payment/{id}"))).containsKey("get");
  }

  @Test
  void requestSchemaCarriesValidationRules() {
    Map<String, Object> schemas = schemas();
    Map<String, Object> request = asMap(schemas.get("PostPaymentRequest"));

    assertThat(request.get("required")).isEqualTo(List.of(
        "card_number", "expiry_month", "expiry_year", "currency", "amount", "cvv"));

    Map<String, Object> properties = asMap(request.get("properties"));
    assertThat(asMap(properties.get("card_number")).get("pattern")).isEqualTo("^[0-9]{14,19}$");
    assertThat(asMap(properties.get("card_number")).get("format")).isEqualTo("password");
    assertThat(asMap(properties.get("cvv")).get("pattern")).isEqualTo("^[0-9]{3,4}$");
    assertThat(asMap(properties.get("cvv")).get("format")).isEqualTo("password");
    assertThat(asMap(properties.get("expiry_month")).get("minimum")).isEqualTo(1);
    assertThat(asMap(properties.get("expiry_month")).get("maximum")).isEqualTo(12);
    assertThat(asMap(properties.get("expiry_year")).get("minimum")).isEqualTo(1);
    assertThat(asMap(properties.get("currency")).get("pattern"))
        .isEqualTo("^\\s*[A-Za-z]{3}\\s*$");
    assertThat(asMap(properties.get("amount")).get("minimum")).isEqualTo(1);
  }

  @Test
  void requiresIdempotencyKeyForPaymentCreation() {
    Map<String, Object> post = asMap(asMap(asMap(loadSpecification().get("paths"))
        .get("/payment")).get("post"));
    Map<String, Object> parameter = asMap(((List<?>) post.get("parameters")).get(0));

    assertThat(parameter.get("name")).isEqualTo("Idempotency-Key");
    assertThat(parameter.get("in")).isEqualTo("header");
    assertThat(parameter.get("required")).isEqualTo(true);
    assertThat(asMap(post.get("responses"))).containsKeys("200", "201", "400", "409", "503");
  }

  @Test
  void declaresFullErrorCodeContract() {
    Map<String, Object> errorCode = asMap(schemas().get("ErrorCode"));
    assertThat(errorCode.get("enum")).isEqualTo(List.of(
        "PAYMENT_REJECTED", "IDEMPOTENCY_KEY_REQUIRED", "IDEMPOTENCY_KEY_CONFLICT",
        "IDEMPOTENCY_KEY_IN_PROGRESS", "PAYMENT_NOT_FOUND", "INVALID_PAYMENT_ID",
        "MALFORMED_REQUEST", "UNAUTHENTICATED", "FORBIDDEN", "BANK_UNAVAILABLE",
        "RETRY_EXHAUSTED", "BANK_REQUEST_INVALID", "UNEXPECTED_ERROR"));
  }

  @Test
  void responseStatusReferencesThePaymentStatusSchema() {
    Map<String, Object> response = asMap(schemas().get("PostPaymentResponse"));
    assertThat(asMap(asMap(response.get("properties")).get("status")).get("$ref"))
        .isEqualTo("#/components/schemas/PaymentStatus");
    assertThat(asMap(schemas().get("PaymentStatus")).get("enum"))
        .isEqualTo(List.of("Pending", "Authorized", "Declined", "Rejected"));
  }

  private Map<String, Object> schemas() {
    return asMap(asMap(loadSpecification().get("components")).get("schemas"));
  }

  private Map<String, Object> loadSpecification() {
    try (InputStream input = getClass().getResourceAsStream("/openapi/payment-gateway.yaml")) {
      assertThat(input).isNotNull();
      return new Yaml().load(input);
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to read OpenAPI specification", ex);
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> asMap(Object value) {
    return (Map<String, Object>) value;
  }
}
