package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.model.ErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Translates domain and framework exceptions into one stable, non-leaking error contract. */
@ControllerAdvice
public class CommonExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(CommonExceptionHandler.class);

  @ExceptionHandler(EventProcessingException.class)
  public ResponseEntity<ErrorResponse> handleException(EventProcessingException ex) {
    LOG.debug("Resource not found: {}", ex.getMessage());
    return response(ErrorCode.PAYMENT_NOT_FOUND, HttpStatus.NOT_FOUND);
  }

  @ExceptionHandler(PaymentRejectedException.class)
  public ResponseEntity<ErrorResponse> handleRejectedPayment(PaymentRejectedException ex) {
    return response(ErrorCode.PAYMENT_REJECTED, HttpStatus.BAD_REQUEST, ex.getMessage());
  }

  @ExceptionHandler(IdempotencyKeyRequiredException.class)
  public ResponseEntity<ErrorResponse> handleIdempotencyKeyRequired(
      IdempotencyKeyRequiredException ex) {
    return response(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, HttpStatus.BAD_REQUEST);
  }

  // Both idempotency failures are 409 but mean different things to the caller: CONFLICT is
  // permanent (wrong body for that key, use a new key), IN_PROGRESS is transient (retry later).
  @ExceptionHandler(IdempotencyConflictException.class)
  public ResponseEntity<ErrorResponse> handleIdempotencyConflict(IdempotencyConflictException ex) {
    return response(ErrorCode.IDEMPOTENCY_KEY_CONFLICT, HttpStatus.CONFLICT);
  }

  @ExceptionHandler(IdempotencyInProgressException.class)
  public ResponseEntity<ErrorResponse> handleIdempotencyInProgress(
      IdempotencyInProgressException ex) {
    return response(ErrorCode.IDEMPOTENCY_KEY_IN_PROGRESS, HttpStatus.CONFLICT);
  }

  /**
   * A retry of a terminal failure returns the stored error code. Only 4XX failures are ever marked
   * terminal, so the replayed status is always 400; the message comes from the code, not from a
   * stored response snapshot.
   */
  @ExceptionHandler(ReplayedFailureException.class)
  public ResponseEntity<ErrorResponse> handleReplayedFailure(ReplayedFailureException ex) {
    return response(ex.errorCode(), HttpStatus.BAD_REQUEST, ex.errorCode().message());
  }

  @ExceptionHandler(BankUnavailableException.class)
  public ResponseEntity<ErrorResponse> handleBankUnavailable(BankUnavailableException ex) {
    LOG.warn("Bank unavailable: {}", ex.getMessage());
    return response(ErrorCode.BANK_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);
  }

  @ExceptionHandler(BankRequestInvalidException.class)
  public ResponseEntity<ErrorResponse> handleBankRequestInvalid(BankRequestInvalidException ex) {
    // The bank says our gateway request is malformed; retrying the same request will not help.
    LOG.warn("Bank rejected the gateway request: {}", ex.getMessage());
    return response(ErrorCode.BANK_REQUEST_INVALID, HttpStatus.BAD_REQUEST);
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
    return response(ErrorCode.FORBIDDEN, HttpStatus.FORBIDDEN);
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ErrorResponse> handleInvalidId(MethodArgumentTypeMismatchException ex) {
    return response(ErrorCode.INVALID_PAYMENT_ID, HttpStatus.BAD_REQUEST);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorResponse> handleMalformedBody(HttpMessageNotReadableException ex) {
    LOG.debug("Malformed request body: {}", ex.getMessage());
    return response(ErrorCode.MALFORMED_REQUEST, HttpStatus.BAD_REQUEST);
  }

  /** Last-resort handler: never expose stack traces or internal messages to the caller. */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
    LOG.error("Unexpected error while processing request", ex);
    return response(ErrorCode.UNEXPECTED_ERROR, HttpStatus.INTERNAL_SERVER_ERROR);
  }

  private ResponseEntity<ErrorResponse> response(ErrorCode errorCode, HttpStatus status) {
    return new ResponseEntity<>(new ErrorResponse(errorCode, errorCode.message()), status);
  }

  private ResponseEntity<ErrorResponse> response(
      ErrorCode errorCode, HttpStatus status, String message) {
    return new ResponseEntity<>(new ErrorResponse(errorCode, message), status);
  }
}
