package com.checkout.payment.gateway.configuration;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import java.time.Clock;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

/**
 * Infrastructure beans shared across layers: the HTTP client for the bank, strict JSON parsing, and
 * a deterministic clock. Business rules never read configuration directly; they receive these
 * typed beans, which keeps them unit-testable without a Spring context.
 */
@Configuration
@EnableConfigurationProperties({BankProperties.class, PaymentProperties.class})
public class ApplicationConfiguration {

  /** Timeouts come from typed properties so a slow bank cannot hold a request thread forever. */
  @Bean
  public RestTemplate restTemplate(RestTemplateBuilder builder, BankProperties properties) {
    return builder
        .setConnectTimeout(properties.connectTimeout())
        .setReadTimeout(properties.readTimeout())
        .build();
  }

  /** Rejects scalar coercions such as {@code 10.50} or {@code "1050"} for the integer amount. */
  @Bean
  public Jackson2ObjectMapperBuilderCustomizer strictScalarCustomizer() {
    return builder -> builder.featuresToDisable(
        DeserializationFeature.ACCEPT_FLOAT_AS_INT,
        MapperFeature.ALLOW_COERCION_OF_SCALARS);
  }

  /**
   * A injectable clock keeps expiry validation deterministic in tests. Production uses the system
   * clock in UTC; no business logic calls {@code YearMonth.now()} directly.
   */
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }
}
