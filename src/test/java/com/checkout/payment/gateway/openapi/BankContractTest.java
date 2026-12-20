package com.checkout.payment.gateway.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** Guards the bank simulator contract that drives its generated models. */
class BankContractTest {

  @Test
  void declaresPaymentEndpointWithIdempotencyKey() {
    Map<String, Object> spec = loadSpecification();
    assertThat(spec.get("openapi")).isEqualTo("3.0.3");

    Map<String, Object> post = asMap(asMap(asMap(spec.get("paths")).get("/payments")).get("post"));
    Map<String, Object> parameter = asMap(((List<?>) post.get("parameters")).get(0));
    assertThat(parameter.get("name")).isEqualTo("Idempotency-Key");
    assertThat(parameter.get("in")).isEqualTo("header");
    assertThat(parameter.get("required")).isEqualTo(true);
  }

  @Test
  void requestSchemaCarriesFieldsAndMasksSensitiveOnes() {
    Map<String, Object> request = asMap(schemas().get("BankPaymentRequest"));
    assertThat(request.get("required")).isEqualTo(List.of(
        "card_number", "expiry_date", "currency", "amount", "cvv"));

    Map<String, Object> properties = asMap(request.get("properties"));
    assertThat(asMap(properties.get("card_number")).get("format")).isEqualTo("password");
    assertThat(asMap(properties.get("cvv")).get("format")).isEqualTo("password");
    assertThat(asMap(properties.get("expiry_date")).get("pattern"))
        .isEqualTo("^(0[1-9]|1[0-2])/[0-9]{4}$");
  }

  @Test
  void responseSchemaCarriesAuthorizationFields() {
    Map<String, Object> response = asMap(schemas().get("BankPaymentResponse"));
    assertThat(response.get("required")).isEqualTo(List.of("authorized", "authorization_code"));
    assertThat(asMap(response.get("properties"))).containsKeys("authorized", "authorization_code");
  }

  @Test
  void generatedRequestMasksPanAndCvvInToString() {
    BankPaymentRequest request = new BankPaymentRequest(
        "2222405343248877", "04/2030", "GBP", 1050, "123");
    String text = request.toString();
    assertThat(text).doesNotContain("2222405343248877").doesNotContain("123");
    assertThat(text).contains("*");
  }

  @Test
  void generatedModelsUseTheDedicatedBankPackage() {
    assertThat(BankPaymentRequest.class.getPackageName())
        .isEqualTo("com.checkout.payment.gateway.bank.model");
    assertThat(BankPaymentResponse.class.getPackageName())
        .isEqualTo("com.checkout.payment.gateway.bank.model");
  }

  private Map<String, Object> schemas() {
    return asMap(asMap(loadSpecification().get("components")).get("schemas"));
  }

  private Map<String, Object> loadSpecification() {
    try (InputStream input = getClass().getResourceAsStream("/openapi/bank-simulator.yaml")) {
      assertThat(input).isNotNull();
      return new Yaml().load(input);
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to read bank OpenAPI specification", ex);
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> asMap(Object value) {
    return (Map<String, Object>) value;
  }
}
