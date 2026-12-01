package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.idempotency.IdempotencyHandler;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.util.CardNumberMasker;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Application service: orchestrates validation, bank authorization, persistence of the internal
 * record and mapping it to the public response. Idempotency is delegated to
 * {@link IdempotencyHandler}; bank details stay in the processor.
 */
@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository repository;
  private final IdempotencyHandler idempotencyHandler;
  private final PaymentRequestValidator validator;
  private final PaymentGatewayProcessor processor;
  private final PaymentResponseFactory responseFactory;

  public PaymentGatewayService(
      PaymentsRepository repository,
      IdempotencyHandler idempotencyHandler,
      PaymentRequestValidator validator,
      PaymentGatewayProcessor processor,
      PaymentResponseFactory responseFactory) {
    this.repository = repository;
    this.idempotencyHandler = idempotencyHandler;
    this.validator = validator;
    this.processor = processor;
    this.responseFactory = responseFactory;
  }

  public PostPaymentResponse getPaymentById(UUID id) {
    PaymentRecord record = repository.get(id).orElseThrow(() -> {
      if (idempotencyHandler.isPending(id)) {
        return new IdempotencyInProgressException(id);
      }
      return new EventProcessingException("Invalid ID");
    });
    return responseFactory.toResponse(record);
  }

  public PostPaymentResponse processPayment(PostPaymentRequest request, String idempotencyKey) {
    String key = idempotencyHandler.normalizeKey(idempotencyKey);
    PaymentRecord record = idempotencyHandler.execute(
        key, request, id -> authorizeAndCreateRecord(id, request));
    return responseFactory.toResponse(record);
  }

  private PaymentRecord authorizeAndCreateRecord(UUID id, PostPaymentRequest request) {
    List<String> errors = validator.validate(request);
    if (!errors.isEmpty()) {
      LOG.info("payment.rejected errorCount={} errors={}", errors.size(), errors);
      throw new PaymentRejectedException(errors.get(0));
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
    LOG.info("payment.processed id={} status={} currency={} amount={} card={}",
        record.id(), authorization.status().getName(), record.currency(), record.amount(),
        CardNumberMasker.mask(request.getCardNumber()));
    return record;
  }
}
