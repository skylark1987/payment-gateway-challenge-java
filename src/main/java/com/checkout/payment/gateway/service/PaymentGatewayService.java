package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.IdempotencyRepository;
import com.checkout.payment.gateway.repository.PaymentsRepository;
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
 * Application service: orchestrates validation, bank authorization, persistence of the internal
 * record and mapping it to the public response. Bank details stay in the processor. A supplied
 * Idempotency-Key is reserved in the repository before the bank call, so a retried request either
 * replays the first response or fails fast while the first attempt is still running.
 */
@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository repository;
  private final PaymentRequestValidator validator;
  private final PaymentGatewayProcessor processor;
  private final PaymentResponseFactory responseFactory;
  private final IdempotencyRepository idempotencyRepository;

  public PaymentGatewayService(
      PaymentsRepository repository,
      PaymentRequestValidator validator,
      PaymentGatewayProcessor processor,
      PaymentResponseFactory responseFactory,
      IdempotencyRepository idempotencyRepository) {
    this.repository = repository;
    this.validator = validator;
    this.processor = processor;
    this.responseFactory = responseFactory;
    this.idempotencyRepository = idempotencyRepository;
  }

  public GetPaymentResponse getPaymentById(UUID id) {
    PaymentRecord record = repository.get(id)
        .orElseThrow(() -> new EventProcessingException("Invalid ID"));
    return responseFactory.toGetResponse(record);
  }

  public PostPaymentResponse processPayment(PostPaymentRequest request, String idempotencyKey) {
    // No key: behaviour is exactly the challenge baseline, every call creates a new payment.
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      return createPayment(request);
    }

    // The fingerprint is computed here but never logged: it is a one-way hash of the six request
    // fields, used only to tell "same retry" from "same key, different body".
    String fingerprint = RequestFingerprinter.fingerprint(request);
    // Reserve before the bank call. Whoever wins putIfAbsent owns this key for the whole attempt;
    // a concurrent retry does not wait on a lock and does not reach the bank (it gets a 409).
    Optional<PostPaymentResponse> replay =
        idempotencyRepository.reserveOrGet(idempotencyKey, fingerprint);
    if (replay.isPresent()) {
      return replay.get();
    }
    try {
      PostPaymentResponse response = createPayment(request);
      // Only a completed attempt is cached. Validation failures and bank 400/503 are released in
      // the catch below, so the client can safely retry with the same key.
      idempotencyRepository.complete(idempotencyKey, response);
      return response;
    } catch (RuntimeException ex) {
      // Failed attempts are not kept: the client can retry with the same key.
      idempotencyRepository.release(idempotencyKey);
      throw ex;
    }
  }

  private PostPaymentResponse createPayment(PostPaymentRequest request) {
    PaymentRecord record = authorizeAndCreateRecord(UUID.randomUUID(), request);
    return responseFactory.toResponse(record);
  }

  private PaymentRecord authorizeAndCreateRecord(UUID id, PostPaymentRequest request) {
    Optional<String> error = validator.validate(request);
    if (error.isPresent()) {
      LOG.info("payment.rejected error={}", error.get());
      throw new PaymentRejectedException(error.get());
    }

    AuthorizationResult authorization = processor.authorizePayment(request);
    // Store the minimum needed for reconciliation: last four only, no PAN and no CVV. Expiry is
    // kept in the record but deliberately never logged (see the log line below).
    PaymentRecord record = new PaymentRecord(
        id,
        authorization.status(),
        authorization.authorizationCode(),
        CardNumberMasker.lastFourAsNumber(request.getCardNumber()),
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
