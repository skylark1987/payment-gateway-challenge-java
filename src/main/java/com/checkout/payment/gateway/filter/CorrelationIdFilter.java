package com.checkout.payment.gateway.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Adds a correlation id to every request and logs one structured access record. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String REQUEST_ID_HEADER = "X-Request-ID";
  public static final String MDC_KEY = "requestId";

  private static final Logger LOG = LoggerFactory.getLogger(CorrelationIdFilter.class);

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
      FilterChain filterChain) throws ServletException, IOException {
    String requestId = sanitize(request.getHeader(REQUEST_ID_HEADER));
    if (requestId == null) {
      requestId = UUID.randomUUID().toString();
    }
    MDC.put(MDC_KEY, requestId);
    response.setHeader(REQUEST_ID_HEADER, requestId);

    long start = System.nanoTime();
    try {
      filterChain.doFilter(request, response);
    } finally {
      long durationMs = (System.nanoTime() - start) / 1_000_000;
      LOG.info("http.request method={} path={} status={} durationMs={}",
          request.getMethod(), request.getRequestURI(), response.getStatus(), durationMs);
      MDC.remove(MDC_KEY);
    }
  }

  /** Prevent header injection or unbounded ids from reaching logs. */
  private String sanitize(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String cleaned = value.replaceAll("[^A-Za-z0-9-]", "");
    return cleaned.isEmpty() ? null : cleaned.substring(0, Math.min(cleaned.length(), 64));
  }
}
