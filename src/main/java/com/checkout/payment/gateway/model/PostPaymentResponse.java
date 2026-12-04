package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** Public payment response: all fields are always present. */
@Schema(description = "Public payment result. The full PAN, CVV and bank authorization code are never exposed.")
public class PostPaymentResponse {
  @Schema(description = "Payment identifier used for retrieval", example = "8a2e5f14-8b1e-4a0c-a3d5-0f7c1c9b6f11")
  private UUID id;

  @Schema(description = "Terminal result: Authorized or Declined")
  private PaymentStatus status;

  @Schema(description = "Last four digits of the card number", example = "8877")
  private int cardNumberLastFour;

  @Schema(description = "Expiry month", example = "4")
  private int expiryMonth;

  @Schema(description = "Expiry year", example = "2030")
  private int expiryYear;

  @Schema(description = "ISO 4217 currency code", example = "GBP")
  private String currency;

  @Schema(description = "Amount in minor currency units", example = "1050")
  private int amount;


  public UUID getId() {
    return id;
  }

  public void setId(UUID id) {
    this.id = id;
  }

  public PaymentStatus getStatus() {
    return status;
  }

  public void setStatus(PaymentStatus status) {
    this.status = status;
  }

  public int getCardNumberLastFour() {
    return cardNumberLastFour;
  }

  public void setCardNumberLastFour(int cardNumberLastFour) {
    this.cardNumberLastFour = cardNumberLastFour;
  }

  public int getExpiryMonth() {
    return expiryMonth;
  }

  public void setExpiryMonth(int expiryMonth) {
    this.expiryMonth = expiryMonth;
  }

  public int getExpiryYear() {
    return expiryYear;
  }

  public void setExpiryYear(int expiryYear) {
    this.expiryYear = expiryYear;
  }

  public String getCurrency() {
    return currency;
  }

  public void setCurrency(String currency) {
    this.currency = currency;
  }

  public int getAmount() {
    return amount;
  }

  public void setAmount(int amount) {
    this.amount = amount;
  }

  @Override
  public String toString() {
    return "PostPaymentResponse{" +
        "id=" + id +
        ", status=" + status +
        ", cardNumberLastFour=" + cardNumberLastFour +
        ", expiryMonth=" + expiryMonth +
        ", expiryYear=" + expiryYear +
        ", currency='" + currency + '\'' +
        ", amount=" + amount +
        '}';
  }
}
