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
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      return createPayment(request);
    }

    String fingerprint = RequestFingerprinter.fingerprint(request);
    Optional<PostPaymentResponse> replay =
        idempotencyRepository.reserveOrGet(idempotencyKey, fingerprint);
    if (replay.isPresent()) {
      LOG.info("payment.idempotent_replay id={}", replay.get().getId());
      return replay.get();
    }
    try {
      PostPaymentResponse response = createPayment(request);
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
    LOG.info("payment.processed id={} status={} currency={} amount={} card={}",
        record.id(), authorization.status().getName(), record.currency(), record.amount(),
        CardNumberMasker.mask(request.getCardNumber()));
    return record;
  }
}
