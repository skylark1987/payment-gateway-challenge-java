package com.checkout.payment.gateway.security;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.model.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * OAuth2 resource-server security for the payment API. The filter chain only requires a valid
 * bearer token for payment endpoints; the required client role is declared on each controller
 * method with {@code @PreAuthorize}. Roles come from {@code resource_access} and are never carried
 * downstream as business identity. Contract tests run with {@code payment.security.enabled=false}
 * so they do not need tokens.
 */
@Configuration
public class SecurityConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(SecurityConfiguration.class);
  private static final String CLIENT_ID = "payment-api";

  @Configuration
  @ConditionalOnProperty(
      name = "payment.security.enabled", havingValue = "true", matchIfMissing = true)
  @EnableMethodSecurity
  static class MethodSecurityConfiguration {
  }

  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http,
      @Value("${payment.security.enabled:true}") boolean securityEnabled,
      ObjectMapper objectMapper) throws Exception {

    http.csrf(AbstractHttpConfigurer::disable);
    if (!securityEnabled) {
      return http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
    }

    AuthenticationEntryPoint entryPoint = (request, response, exception) ->
        writeError(response, objectMapper, HttpStatus.UNAUTHORIZED,
            ErrorCode.UNAUTHENTICATED, exception);
    AccessDeniedHandler deniedHandler = (request, response, exception) ->
        writeError(response, objectMapper, HttpStatus.FORBIDDEN,
            ErrorCode.FORBIDDEN, exception);

    return http
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth -> auth
            .requestMatchers("/payment", "/payment/**").authenticated()
            .anyRequest().permitAll())
        .oauth2ResourceServer(oauth -> oauth
            .authenticationEntryPoint(entryPoint)
            .accessDeniedHandler(deniedHandler)
            .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
        .build();
  }

  /**
   * Reads Keycloak client roles from {@code resource_access} into Spring {@code ROLE_*} authorities.
   *
   * <p>Using Spring's built-in converter with a custom authorities mapper (instead of a hand-rolled
   * JWT filter) keeps signature verification and claim handling on the framework path. The
   * authorities only drive {@code @PreAuthorize} checks; they are never stored on the payment.
   */
  private JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt -> {
      Map<String, Object> resourceAccess = jwt.getClaim("resource_access");
      if (resourceAccess == null || !(resourceAccess.get(CLIENT_ID) instanceof Map<?, ?> client)) {
        return List.of();
      }
      if (!(client.get("roles") instanceof Collection<?> roles)) {
        return List.of();
      }
      return roles.stream()
          .filter(String.class::isInstance)
          .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role))
          .toList();
    });
    return converter;
  }

  private void writeError(HttpServletResponse response, ObjectMapper objectMapper,
      HttpStatus status, ErrorCode errorCode, Exception cause) throws IOException {
    LOG.warn("security.failed status={} reason={}", status.value(),
        cause.getClass().getSimpleName());
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    objectMapper.writeValue(response.getOutputStream(),
        new ErrorResponse(errorCode, errorCode.message()));
  }
}
