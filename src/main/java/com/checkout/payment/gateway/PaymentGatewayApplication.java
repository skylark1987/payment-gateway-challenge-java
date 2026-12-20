package com.checkout.payment.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot entry point. Component scanning covers the whole {@code com.checkout.payment.gateway}
 * package, so the layered beans (controller, service, processor, adapters) are wired automatically;
 * there is deliberately no manual assembly here. Scheduling drives the background retry worker.
 */
@SpringBootApplication
@EnableScheduling
public class PaymentGatewayApplication {

  public static void main(String[] args) {
    SpringApplication.run(PaymentGatewayApplication.class, args);
  }

}
