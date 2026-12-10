package com.checkout.payment.gateway.controller;

import com.checkout.payment.gateway.model.ErrorResponse;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Payments", description = "Create and retrieve card payments")
@RestController("api")
public class PaymentGatewayController {

  private final PaymentGatewayService paymentGatewayService;

  public PaymentGatewayController(PaymentGatewayService paymentGatewayService) {
    this.paymentGatewayService = paymentGatewayService;
  }

  @PostMapping(value = "/payment",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(summary = "Authorize a card payment",
      description = "Validates merchant input, asks the acquiring bank to authorize, and stores the terminal result. An Idempotency-Key reserves the attempt: retries replay the first response, or get 409 while it is still running. Requires the payment_write client role.")
  @ApiResponses({
      @ApiResponse(responseCode = "201", description = "Payment created with Authorized or Declined status, or the first response replayed for a repeated Idempotency-Key",
          headers = @Header(name = "Location", description = "URL of the created payment resource"),
          content = @Content(schema = @Schema(implementation = PostPaymentResponse.class))),
      @ApiResponse(responseCode = "400", description = "PAYMENT_REJECTED, MALFORMED_REQUEST or BANK_REQUEST_INVALID",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED - missing or invalid bearer token",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "403", description = "FORBIDDEN - token lacks payment_write",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "409", description = "IDEMPOTENCY_KEY_CONFLICT (different body) or IDEMPOTENCY_KEY_IN_PROGRESS (earlier attempt still running)",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "503", description = "BANK_UNAVAILABLE - bank call failed, safe to retry",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  })
  // Thin controller: no business logic here. It only forwards the optional Idempotency-Key;
  // the service owns the reserve/replay/conflict decision and the repository owns the state.
  // A replay still returns 201 + Location so a retried client sees the same resource contract.
  @PreAuthorize("hasRole('payment_write')")
  public ResponseEntity<PostPaymentResponse> processPayment(
      @RequestBody PostPaymentRequest request,
      @RequestHeader(value = "Idempotency-Key", required = false)
      @Parameter(description = "Optional client-generated key; retries with the same key return the first payment instead of calling the bank again",
          example = "order-123") String idempotencyKey) {
    PostPaymentResponse created = paymentGatewayService.processPayment(request, idempotencyKey);
    URI location = ServletUriComponentsBuilder.fromCurrentRequest()
        .path("/{id}")
        .buildAndExpand(created.getId())
        .toUri();
    return ResponseEntity.created(location).body(created);
  }

  @GetMapping(value = "/payment/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(summary = "Retrieve a payment",
      description = "Returns the stored payment result by id. Requires the payment_read client role.")
  @ApiResponses({
      @ApiResponse(responseCode = "200", description = "Stored payment result",
          content = @Content(schema = @Schema(implementation = GetPaymentResponse.class))),
      @ApiResponse(responseCode = "400", description = "INVALID_PAYMENT_ID - path segment is not a UUID",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED - missing or invalid bearer token",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "403", description = "FORBIDDEN - token lacks payment_read",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "404", description = "PAYMENT_NOT_FOUND - unknown id",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  })
  @PreAuthorize("hasRole('payment_read')")
  public ResponseEntity<GetPaymentResponse> getPostPaymentEventById(@PathVariable UUID id) {
    return new ResponseEntity<>(paymentGatewayService.getPaymentById(id), HttpStatus.OK);
  }
}
