package com.checkout.payment.gateway.processor;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.NonRetryableFailure;
import com.checkout.payment.gateway.mapper.PaymentRequestMapper;
import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.repository.PaymentsRepository.RequestSnapshot;
import com.checkout.payment.gateway.repository.PaymentsRepository.RetryCandidate;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.util.CardNumberMasker;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import com.checkout.payment.gateway.worker.RetryBackoff;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Owns the authorization lifecycle: talks to the acquiring bank, stores the internal
 * {@link PaymentRecord} and drives background retries. It returns no public DTO — mapping the
 * record to a response belongs to the client-facing service. Metrics are cross-cutting and handled
 * by PaymentMetricsAspect, so this class knows nothing about observability.
 *
 * <p>Validation is deliberately not here: the client-facing service validates a new request, while
 * a background retry reuses the snapshot that was already validated on the first attempt. Both
 * paths call {@link #authorize} so the bank call, record storage and failure routing are written
 * once. The row is already PROCESSING and owned by {@code key} when {@code authorize} starts; a
 * success completes it and a failure is routed by {@link #recordFailure} to FAILED (4XX or an
 * exhausted retry budget) or RETRYABLE with a persisted {@code next_retry_at} (everything else).
 */
@Component
public class PaymentGatewayProcessor {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayProcessor.class);

  private final PaymentRequestMapper requestMapper;
  private final BankClient bankClient;
  private final PaymentsRepository repository;
  private final CardDataCipher cardDataCipher;
  private final int maxAttempts;
  private final RetryBackoff retryDelays;

  @Autowired
  public PaymentGatewayProcessor(
      PaymentRequestMapper requestMapper,
      BankClient bankClient,
      PaymentsRepository repository,
      CardDataCipher cardDataCipher,
      @Value("${payment.retry.max-attempts:5}") int maxAttempts,
      RetryBackoff retryDelays) {
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("payment.retry.max-attempts must be positive");
    }
    this.requestMapper = requestMapper;
    this.bankClient = bankClient;
    this.repository = repository;
    this.cardDataCipher = cardDataCipher;
    this.maxAttempts = maxAttempts;
    this.retryDelays = retryDelays;
  }

  /** Test constructor with the default retry budget and real jitter settings. */
  public PaymentGatewayProcessor(
      PaymentRequestMapper requestMapper,
      BankClient bankClient,
      PaymentsRepository repository,
      CardDataCipher cardDataCipher) {
    this(requestMapper, bankClient, repository, cardDataCipher, 5,
        new RetryBackoff(5000, 60000, 0.5));
  }

  /**
   * Authorizes a reserved payment, stores the outcome and returns the internal record. The payment
   * id is the one the repository generated at reservation, so it doubles as the bank idempotency
   * key on every attempt, including background retries. No validation or response mapping happens
   * here.
   */
  public PaymentRecord authorize(String key, UUID paymentId, PostPaymentRequest request) {
    return authorize(key, paymentId, request, 0);
  }

  /** The client path starts with zero worker retries; a worker passes its claimed retry count. */
  PaymentRecord authorize(String key, UUID paymentId, PostPaymentRequest request, int retryCount) {
    try {
      PaymentRecord record = authorizePayment(request, paymentId);
      repository.complete(key, record);
      return record;
    } catch (RuntimeException ex) {
      recordFailure(key, ex, retryCount);
      throw ex;
    }
  }

  /**
   * The only path that talks to the bank. It knows nothing about validation or persistence: the
   * service validates before calling {@link #authorize} and this processor stores the result
   * afterwards, so this method is a pure translate → authorize → translate step that returns the
   * internal record. {@code paymentId} is passed on as the bank's idempotency key so a retried
   * attempt cannot authorize twice. PAN/CVV stay only in the reservation snapshot; the record
   * carries the masked last four and the write-only authorization code.
   */
  public PaymentRecord authorizePayment(PostPaymentRequest request, UUID paymentId) {
    BankPaymentRequest bankRequest = requestMapper.toBankRequest(request);
    BankPaymentResponse bankResponse = bankClient.authorize(bankRequest, paymentId.toString());
    PaymentStatus status = PaymentStatus.fromAuthorized(bankResponse.getAuthorized());
    PaymentRecord record = new PaymentRecord(
        paymentId,
        status,
        bankResponse.getAuthorizationCode(),
        CardNumberMasker.lastFourAsNumber(request.getCardNumber()),
        request.getExpiryMonth(),
        request.getExpiryYear(),
        CurrencyNormalizer.normalize(request.getCurrency()),
        request.getAmount());
    // Structured fields only: id, status, currency, amount and a masked card. No PAN, no CVV, no
    // expiry (cardholder data with no troubleshooting value), no authorization_code (internal).
    LOG.info("payment.processed id={} status={} currency={} amount={} card={}",
        paymentId, status.getName(), record.currency(), record.amount(),
        CardNumberMasker.mask(request.getCardNumber()));
    return record;
  }

  /**
   * Only 4XX client errors are terminal. Everything else — including an unexpected 500 after the
   * bank call — is retried with the same payment id, so a lost or late failure can still resolve to
   * the bank's real answer instead of being frozen as a final error. Only the error code is stored.
   */
  private void recordFailure(String key, RuntimeException ex, int retryCount) {
    if (ex instanceof NonRetryableFailure terminal) {
      repository.fail(key, terminal.errorCode());
      return;
    }
    if (retryCount >= maxAttempts) {
      LOG.warn("payment.retry.exhausted key={} retry_count={} max_attempts={}", key, retryCount,
          maxAttempts);
      repository.fail(key, ErrorCode.RETRY_EXHAUSTED);
      return;
    }
    // retryCount is the number of worker attempts already made, so the next attempt is +1.
    repository.markRetryable(key, retryDelays.delayFor(retryCount + 1));
  }

  /**
   * Background retry pass: claims the RETRYABLE rows whose {@code next_retry_at} has elapsed and
   * re-authorizes each with its original payment id. The claim returns the incremented
   * {@code retry_count}, which decides whether the next failure schedules another delay or becomes
   * {@code RETRY_EXHAUSTED}. Clients need not be present — the request is rebuilt from the encrypted
   * snapshot stored at reservation and is not validated again. Keeps going after a failed attempt so
   * one bad row cannot block the batch. Returns the number of attempts made for the worker's log.
   */
  public int retryPendingPayments() {
    return retryPendingPayments(Instant.now());
  }

  /** Same pass with an explicit clock, so tests can advance past a persisted next_retry_at. */
  public int retryPendingPayments(Instant now) {
    List<RetryCandidate> candidates = repository.claimRetryable(now);
    for (RetryCandidate candidate : candidates) {
      try {
        authorize(candidate.key(), candidate.paymentId(), rebuild(candidate.snapshot()),
            candidate.retryCount());
        LOG.info("payment.retry.completed key={} id={}", candidate.key(), candidate.paymentId());
      } catch (RuntimeException ex) {
        // The shared authorize path already moved the row to RETRYABLE (or FAILED for a 4XX). Only
        // skip to the next candidate here.
        LOG.warn("payment.retry.failed key={} id={} error={}", candidate.key(),
            candidate.paymentId(), ex.getClass().getSimpleName());
      }
    }
    return candidates.size();
  }

  /** Restores a PostPaymentRequest from the encrypted snapshot, in memory only. */
  private PostPaymentRequest rebuild(RequestSnapshot snapshot) {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber(cardDataCipher.decrypt(snapshot.encryptedCardNumber()));
    request.setCvv(cardDataCipher.decrypt(snapshot.encryptedCvv()));
    request.setExpiryMonth(snapshot.expiryMonth());
    request.setExpiryYear(snapshot.expiryYear());
    request.setCurrency(snapshot.currency());
    request.setAmount(snapshot.amount());
    return request;
  }
}
