package com.checkout.payment.gateway.controller;

import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.PaymentGatewayService.PaymentOutcome;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** Thin HTTP layer: maps URLs to the application service and contains no business logic. */
@RestController("api")
public class PaymentGatewayController {

  private final PaymentGatewayService paymentGatewayService;

  public PaymentGatewayController(PaymentGatewayService paymentGatewayService) {
    this.paymentGatewayService = paymentGatewayService;
  }

  @PostMapping(value = "/payment",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  // Thin controller: no business logic here. It only forwards the mandatory Idempotency-Key
  // and maps the service's replay flag onto HTTP semantics: a new payment is 201 + Location,
  // while a replay of an already-created one is 200 (nothing was created by this request).
  // The header is left to the service to validate so every entry point gets the same 400 error
  // code, and Spring's own missing-header exception never leaks its default message.
  @PreAuthorize("hasRole('payment_write')")
  public ResponseEntity<PostPaymentResponse> processPayment(
      @RequestBody PostPaymentRequest request,
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
    PaymentOutcome outcome = paymentGatewayService.processPayment(request, idempotencyKey);
    PostPaymentResponse body = outcome.response();
    if (outcome.replayed()) {
      return ResponseEntity.ok(body);
    }
    URI location = ServletUriComponentsBuilder.fromCurrentRequest()
        .path("/{id}")
        .buildAndExpand(body.getId())
        .toUri();
    return ResponseEntity.created(location).body(body);
  }

  @GetMapping(value = "/payment/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
  @PreAuthorize("hasRole('payment_read')")
  public ResponseEntity<GetPaymentResponse> getPostPaymentEventById(@PathVariable UUID id) {
    return new ResponseEntity<>(paymentGatewayService.getPaymentById(id), HttpStatus.OK);
  }
}
