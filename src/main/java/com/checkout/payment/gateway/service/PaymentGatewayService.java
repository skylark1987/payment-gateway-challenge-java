package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.RetryableFailure;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.ErrorOutcome;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.IdempotencyRepository;
import com.checkout.payment.gateway.repository.IdempotencyRepository.Attempt;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.util.CardNumberMasker;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import com.checkout.payment.gateway.util.RequestFingerprinter;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Application service: orchestrates validation, bank authorization, persistence of the internal
 * record and mapping it to the public response. Bank details stay in the processor. A supplied
 * Idempotency-Key is reserved in H2 before the bank call, so a retried request either replays the
 * first response, resumes a retryable attempt with the same payment id, or fails fast while the
 * first attempt is still running. The payment id is also the idempotency key sent to the bank.
 *
 * <p>The PAN is encrypted before it reaches the record, so H2 holds only ciphertext plus the
 * masked last four. Decryption is intentionally not exposed through the controller — see
 * {@link #getCardNumberForReconciliation(UUID)}.
 */
@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository repository;
  private final PaymentRequestValidator validator;
  private final PaymentGatewayProcessor processor;
  private final PaymentResponseFactory responseFactory;
  private final IdempotencyRepository idempotencyRepository;
  private final CardDataCipher cardDataCipher;

  public PaymentGatewayService(
      PaymentsRepository repository,
      PaymentRequestValidator validator,
      PaymentGatewayProcessor processor,
      PaymentResponseFactory responseFactory,
      IdempotencyRepository idempotencyRepository,
      CardDataCipher cardDataCipher) {
    this.repository = repository;
    this.validator = validator;
    this.processor = processor;
    this.responseFactory = responseFactory;
    this.idempotencyRepository = idempotencyRepository;
    this.cardDataCipher = cardDataCipher;
  }

  public GetPaymentResponse getPaymentById(UUID id) {
    PaymentRecord record = repository.get(id)
        .orElseThrow(() -> new EventProcessingException("Invalid ID"));
    return responseFactory.toGetResponse(record);
  }

  /**
   * Internal reconciliation helper: restores the PAN from the stored ciphertext. Deliberately not
   * mapped to any controller/endpoint — exposing a decrypted PAN over the API would defeat the
   * point of storing it encrypted. A real deployment would gate this behind audit logging and a
   * separate back-office role; here it exists so the encrypt/decrypt round trip is exercised.
   */
  public String getCardNumberForReconciliation(UUID id) {
    PaymentRecord record = repository.get(id)
        .orElseThrow(() -> new EventProcessingException("Invalid ID"));
    return cardDataCipher.decrypt(record.encryptedCardNumber());
  }

  /**
   * Creates a payment, or replays the first response for a completed idempotency key. The
   * {@code replayed} flag travels to the controller so it can answer 200 on a replay and 201 on a
   * real creation — the body is identical either way, only the HTTP semantics differ.
   */
  public PaymentOutcome processPayment(PostPaymentRequest request, String idempotencyKey) {
    // The id exists before the bank call: it is both the stored payment id and the key sent to
    // the bank. A retried attempt takes the id saved in H2 instead of generating a new one.
    UUID paymentId = UUID.randomUUID();
    // No client key: behaviour is exactly the challenge baseline, every call creates a payment.
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      return new PaymentOutcome(createPayment(request, paymentId), false);
    }

    // The fingerprint is computed here but never logged: it is a one-way hash of the six request
    // fields, used only to tell "same retry" from "same key, different body".
    String fingerprint = RequestFingerprinter.fingerprint(request);
    // The H2 primary key decides ownership atomically. A concurrent retry neither waits nor
    // reaches the bank; it gets 409 IDEMPOTENCY_KEY_IN_PROGRESS.
    Attempt attempt = idempotencyRepository.begin(idempotencyKey, fingerprint, paymentId);
    if (attempt.isReplay()) {
      return new PaymentOutcome(attempt.replay(), true);
    }

    PostPaymentResponse response;
    try {
      response = createPayment(request, attempt.paymentId());
    } catch (RuntimeException ex) {
      // Retryable failures can be resumed with the same payment id; everything else is terminal
      // and stores its error response so a retry replays it instead of calling the bank again.
      if (ex instanceof RetryableFailure) {
        idempotencyRepository.markRetryable(idempotencyKey);
      } else {
        idempotencyRepository.fail(idempotencyKey, terminalFailure(ex));
      }
      throw ex;
    }
    idempotencyRepository.complete(idempotencyKey, response);
    return new PaymentOutcome(response, false);
  }

  /** The payment body plus whether it came from a completed prior attempt. */
  public record PaymentOutcome(PostPaymentResponse response, boolean replayed) {
  }

  /** The error contract a terminal failure will replay for this key. */
  private ErrorOutcome terminalFailure(RuntimeException ex) {
    if (ex instanceof PaymentRejectedException) {
      return new ErrorOutcome(HttpStatus.BAD_REQUEST.value(), ErrorCode.PAYMENT_REJECTED,
          ex.getMessage());
    }
    if (ex instanceof BankRequestInvalidException) {
      return new ErrorOutcome(HttpStatus.BAD_REQUEST.value(), ErrorCode.BANK_REQUEST_INVALID,
          ErrorCode.BANK_REQUEST_INVALID.message());
    }
    return new ErrorOutcome(HttpStatus.INTERNAL_SERVER_ERROR.value(), ErrorCode.UNEXPECTED_ERROR,
        ErrorCode.UNEXPECTED_ERROR.message());
  }

  private PostPaymentResponse createPayment(PostPaymentRequest request, UUID paymentId) {
    PaymentRecord record = authorizeAndCreateRecord(paymentId, request);
    return responseFactory.toResponse(record);
  }

  private PaymentRecord authorizeAndCreateRecord(UUID id, PostPaymentRequest request) {
    Optional<String> error = validator.validate(request);
    if (error.isPresent()) {
      LOG.info("payment.rejected error={}", error.get());
      throw new PaymentRejectedException(error.get());
    }

    AuthorizationResult authorization = processor.authorizePayment(request, id);
    // The PAN is encrypted before it enters the record; only the masked last four stays in the
    // clear. CVV is never stored, encrypted or otherwise. Expiry is kept but never logged.
    PaymentRecord record = new PaymentRecord(
        id,
        authorization.status(),
        authorization.authorizationCode(),
        CardNumberMasker.lastFourAsNumber(request.getCardNumber()),
        cardDataCipher.encrypt(request.getCardNumber()),
        request.getExpiryMonth(),
        request.getExpiryYear(),
        CurrencyNormalizer.normalize(request.getCurrency()),
        request.getAmount());
    repository.add(record);
    // Structured fields only: id, status, currency, amount and a masked card. No PAN, no CVV, no
    // expiry (cardholder data with no troubleshooting value), no authorization_code (internal).
    LOG.info("payment.processed id={} status={} currency={} amount={} card={}",
        record.id(), authorization.status().getName(), record.currency(), record.amount(),
        CardNumberMasker.mask(request.getCardNumber()));
    return record;
  }
}
