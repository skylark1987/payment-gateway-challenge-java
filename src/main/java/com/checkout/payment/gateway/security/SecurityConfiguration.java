package com.checkout.payment.gateway.security;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.model.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * OAuth2 resource-server security for the payment API. Any valid signed JWT is enough; the
 * application does not read claims or carry caller identity downstream. Contract tests run with
 * {@code payment.security.enabled=false} so they do not need tokens.
 */
@Configuration
public class SecurityConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(SecurityConfiguration.class);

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
            .requestMatchers("/payment/**").authenticated()
            .anyRequest().permitAll())
        .oauth2ResourceServer(oauth -> oauth
            .authenticationEntryPoint(entryPoint)
            .accessDeniedHandler(deniedHandler)
            .jwt(Customizer.withDefaults()))
        .build();
  }

  private void writeError(HttpServletResponse response, ObjectMapper objectMapper,
      HttpStatus status, ErrorCode errorCode, Exception cause) throws IOException {
    LOG.warn("security.failed status={} reason={}", status.value(),
        cause.getClass().getSimpleName());
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    objectMapper.writeValue(response.getOutputStream(), new ErrorResponse(errorCode));
  }
}
