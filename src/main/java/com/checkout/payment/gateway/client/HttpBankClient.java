package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.configuration.BankProperties;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/** HTTP adapter for the acquiring bank simulator. */
@Component
public class HttpBankClient implements BankClient {

  private static final Logger LOG = LoggerFactory.getLogger(HttpBankClient.class);
  private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

  private final RestTemplate restTemplate;
  private final URI paymentsEndpoint;

  public HttpBankClient(RestTemplate restTemplate, BankProperties properties) {
    this.restTemplate = restTemplate;
    this.paymentsEndpoint = URI.create(properties.normalizedBaseUrl() + "/payments");
  }

  /**
   * Maps transport failures onto the two bank exception types so the web layer can return a stable
   * 400 vs 503 split. 400 means our request was malformed (retrying won't help); everything else is
   * treated as unavailable (safe to retry).
   */
  @Override
  public BankPaymentResponse authorize(BankPaymentRequest request, String idempotencyKey) {
    HttpHeaders headers = new HttpHeaders();
    headers.set(IDEMPOTENCY_HEADER, idempotencyKey);
    try {
      ResponseEntity<BankPaymentResponse> response = restTemplate.postForEntity(
          paymentsEndpoint, new HttpEntity<>(request, headers), BankPaymentResponse.class);
      if (response.getBody() == null) {
        throw new BankUnavailableException("Bank returned an empty response");
      }
      return response.getBody();
    } catch (HttpStatusCodeException ex) {
      // Never log the request body: it contains the PAN and CVV.
      LOG.warn("Bank responded with HTTP {}", ex.getStatusCode());
      if (ex.getStatusCode().value() == 400) {
        throw new BankRequestInvalidException("Bank reported an invalid gateway request");
      }
      throw new BankUnavailableException("Bank responded with " + ex.getStatusCode());
    } catch (RestClientException ex) {
      LOG.warn("Could not contact the bank at {}", paymentsEndpoint.getHost(), ex);
      throw new BankUnavailableException("Could not contact the bank");
    }
  }
}
