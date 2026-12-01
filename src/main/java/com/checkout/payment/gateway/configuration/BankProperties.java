package com.checkout.payment.gateway.configuration;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for the acquiring bank adapter.
 *
 * <p>Using a validated, typed properties object instead of scattered {@code @Value} strings keeps
 * the adapter independent of Spring expression syntax and makes the configuration easy to assert
 * in unit tests.
 */
@ConfigurationProperties(prefix = "bank.simulator")
public record BankProperties(String baseUrl, Duration connectTimeout, Duration readTimeout) {

  public BankProperties {
    baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://localhost:8080" : baseUrl;
    connectTimeout = connectTimeout == null ? Duration.ofSeconds(10) : connectTimeout;
    readTimeout = readTimeout == null ? Duration.ofSeconds(10) : readTimeout;
  }

  /** Base URL without a trailing slash, so endpoint paths can be appended safely. */
  public String normalizedBaseUrl() {
    return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
  }
}
