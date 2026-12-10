package com.checkout.payment.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot entry point. Component scanning covers the whole {@code com.checkout.payment.gateway}
 * package, so the layered beans (controller, service, processor, adapters) are wired automatically;
 * there is deliberately no manual assembly here.
 */
@SpringBootApplication
public class PaymentGatewayApplication {

  public static void main(String[] args) {
    SpringApplication.run(PaymentGatewayApplication.class, args);
  }

}
