package com.checkout.payment.gateway.configuration;

import com.checkout.payment.gateway.util.IdGenerator;
import com.checkout.payment.gateway.util.UuidIdGenerator;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

@Configuration
@EnableConfigurationProperties({BankProperties.class, PaymentProperties.class})
public class ApplicationConfiguration {

  @Bean
  public RestTemplate restTemplate(RestTemplateBuilder builder, BankProperties properties) {
    return builder
        .setConnectTimeout(properties.connectTimeout())
        .setReadTimeout(properties.readTimeout())
        .build();
  }

  /**
   * A injectable clock keeps expiry validation deterministic in tests. Production uses the system
   * clock in UTC; no business logic calls {@code YearMonth.now()} directly.
   */
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  public IdGenerator idGenerator() {
    return new UuidIdGenerator();
  }
}
