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
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Infrastructure beans shared across layers: the HTTP client for the bank, strict JSON parsing, and
 * a deterministic clock. Business rules never read configuration directly; they receive these
 * typed beans, which keeps them unit-testable without a Spring context.
 */
@Configuration
@EnableConfigurationProperties({BankProperties.class, PaymentProperties.class})
public class ApplicationConfiguration implements WebMvcConfigurer {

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

  /**
   * Exposes the OpenAPI contract as a documentation resource. The spec lives under {@code openapi/}
   * because it drives model generation, not because it is a general static asset; Swagger UI is
   * pointed at it via {@code springdoc.swagger-ui.url} so the served docs are the same contract the
   * code is generated from.
   */
  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry.addResourceHandler("/openapi/**")
        .addResourceLocations("classpath:/openapi/");
  }
}
