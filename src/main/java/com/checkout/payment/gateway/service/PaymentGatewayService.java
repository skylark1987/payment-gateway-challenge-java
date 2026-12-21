package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyKeyRequiredException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.ReplayedFailureException;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.repository.PaymentsRepository.Attempt;
import com.checkout.payment.gateway.repository.PaymentsRepository.RequestSnapshot;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.util.CardNumberMasker;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import com.checkout.payment.gateway.util.RequestFingerprinter;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Client-facing use case: validates the mandatory key and the request, reserves the key in H2, and
 * either replays a terminal result or delegates the authorization to {@link PaymentGatewayProcessor}.
 * It owns all mapping from the internal {@link PaymentRecord} to public DTOs via
 * {@link PaymentResponseFactory}; the processor only returns records.
 *
 * <p>Every payment must carry an Idempotency-Key. The repository generates the payment id and
 * reserves the key before the bank call, so a retried request either replays the first response,
 * gets 409 while the first attempt is still running, or (once the worker has finished a retryable
 * one) replays its terminal result. The payment id doubles as the bank's idempotency key.
 *
 * <p>Validation belongs here, not in the processor, because a background retry reuses the snapshot
 * that was already validated on the first attempt and must not validate again. A validation failure
 * is rejected immediately and never reserves the key: no row is written, so a corrected retry can
 * reuse the same key. The reservation stores an encrypted snapshot (PAN + CVV) so the worker can
 * rebuild the bank request with no client present. No response DTO is ever persisted: a replay is
 * rebuilt from the row's payment columns, or translated from its stored error code.
 */
@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository repository;
  private final PaymentRequestValidator validator;
  private final PaymentResponseFactory responseFactory;
  private final CardDataCipher cardDataCipher;
  private final PaymentGatewayProcessor processor;

  public PaymentGatewayService(
      PaymentsRepository repository,
      PaymentRequestValidator validator,
      PaymentResponseFactory responseFactory,
      CardDataCipher cardDataCipher,
      PaymentGatewayProcessor processor) {
    this.repository = repository;
    this.validator = validator;
    this.responseFactory = responseFactory;
    this.cardDataCipher = cardDataCipher;
    this.processor = processor;
  }

  public GetPaymentResponse getPaymentById(UUID id) {
    PaymentRecord record = repository.get(id)
        .orElseThrow(() -> new EventProcessingException("Invalid ID"));
    return responseFactory.toGetResponse(record);
  }

  /**
   * Creates a payment, or replays the first response for an already-used idempotency key. The
   * {@code replayed} flag travels to the controller so it can answer 200 on a replay and 201 on a
   * real creation — the body is identical either way, only the HTTP semantics differ.
   */
  public PaymentOutcome processPayment(PostPaymentRequest request, String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new IdempotencyKeyRequiredException();
    }
    // Validate before touching the idempotency table. A rejection reserves nothing, so no row is
    // written and the same key stays available for a corrected retry. The bank is never called.
    Optional<String> error = validator.validate(request);
    if (error.isPresent()) {
      LOG.info("payment.rejected error={}", error.get());
      throw new PaymentRejectedException(error.get());
    }
    // The fingerprint is computed here but never logged: it is a one-way hash of the six request
    // fields, used only to tell "same retry" from "same key, different body".
    String fingerprint = RequestFingerprinter.fingerprint(request);
    // Persist an encrypted copy of the fields needed to rebuild the bank request before the bank
    // call, so a timeout/lost response can be retried with no client present.
    RequestSnapshot snapshot = snapshotOf(request);
    // The H2 unique key decides ownership atomically. A concurrent retry neither waits nor
    // reaches the bank; it gets 409 IDEMPOTENCY_KEY_IN_PROGRESS.
    Attempt attempt = repository.begin(idempotencyKey, fingerprint, snapshot);
    if (attempt.isReplay()) {
      // The row stores a terminal outcome, not a response body. Mapping is our job: a completed
      // payment becomes a public DTO, a failed one keeps only its code for the web layer to render.
      if (attempt.errorCode() != null) {
        throw new ReplayedFailureException(attempt.errorCode());
      }
      return new PaymentOutcome(responseFactory.toResponse(attempt.record()), true);
    }
    PaymentRecord record = processor.authorize(
        idempotencyKey, attempt.paymentId(), request);
    return new PaymentOutcome(responseFactory.toResponse(record), false);
  }

  /** Builds the retry snapshot from an already-validated request; every field is present. */
  private RequestSnapshot snapshotOf(PostPaymentRequest request) {
    return new RequestSnapshot(
        cardDataCipher.encrypt(request.getCardNumber()),
        cardDataCipher.encrypt(request.getCvv()),
        CardNumberMasker.lastFourAsNumber(request.getCardNumber()),
        request.getExpiryMonth(),
        request.getExpiryYear(),
        CurrencyNormalizer.normalize(request.getCurrency()),
        request.getAmount());
  }

  /** The payment body plus whether it came from a completed prior attempt. */
  public record PaymentOutcome(PostPaymentResponse response, boolean replayed) {
  }
}
