package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;

/**
 * Port for the acquiring bank. The gateway depends on this abstraction, not on HTTP or on
 * Mountebank, so the bank can be replaced by a stub, a different acquirer or a queue-based
 * adapter without changing the service layer.
 */
public interface BankClient {

  /**
   * @param idempotencyKey the payment id, so the bank can deduplicate a retried authorization
   */
  BankPaymentResponse authorize(BankPaymentRequest request, String idempotencyKey);
}
