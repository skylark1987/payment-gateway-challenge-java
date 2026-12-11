package com.checkout.payment.gateway.processor;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.mapper.PaymentRequestMapper;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Owns the entire interaction with the acquiring bank: translates the merchant request, requests
 * authorization and turns the bank's answer into an internal result (status plus authorization
 * code). Metrics are cross-cutting and handled by PaymentMetricsAspect, so this class knows
 * nothing about observability.
 */
@Component
public class PaymentGatewayProcessor {

  private final PaymentRequestMapper requestMapper;
  private final BankClient bankClient;

  public PaymentGatewayProcessor(
      PaymentRequestMapper requestMapper,
      BankClient bankClient) {
    this.requestMapper = requestMapper;
    this.bankClient = bankClient;
  }

  /**
   * The only path that talks to the bank. It knows nothing about validation or persistence: the
   * service validates before calling it and stores the result afterwards, so this method is a pure
   * translate → authorize → translate step. {@code paymentId} is passed on as the bank's
   * idempotency key so a retried attempt cannot authorize twice at the acquirer.
   */
  public AuthorizationResult authorizePayment(PostPaymentRequest request, UUID paymentId) {
    BankPaymentRequest bankRequest = requestMapper.toBankRequest(request);
    BankPaymentResponse bankResponse = bankClient.authorize(bankRequest, paymentId.toString());
    return new AuthorizationResult(
        PaymentStatus.fromAuthorized(bankResponse.authorized()), bankResponse.authorizationCode());
  }
}
