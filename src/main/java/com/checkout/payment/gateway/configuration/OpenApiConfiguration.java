package com.checkout.payment.gateway.configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Machine-readable API contract served at /v3/api-docs. */
@Configuration
public class OpenApiConfiguration {

  private static final String BEARER_JWT = "bearer-jwt";

  @Bean
  OpenAPI paymentApi() {
    return new OpenAPI()
        .info(new Info()
            .title("Payment Gateway API")
            .version("v1")
            .description("Checkout.com engineering assessment: card payment authorization and retrieval."))
        .addServersItem(new Server().url("http://localhost:8090").description("Local development"))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_JWT))
        .components(new Components().addSecuritySchemes(BEARER_JWT,
            new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Keycloak-issued JWT. POST /payment needs payment_write; GET /payment/{id} needs payment_read.")));
  }
}
