package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;

/**
 * Payment details supplied by a merchant. Card number and CVV are strings so that leading zeros
 * are preserved and numeric-only validation can be applied before calling the bank.
 */
@Schema(description = "Merchant payment request. Card number and CVV are strings to preserve leading zeros.")
public class PostPaymentRequest implements Serializable {

  @Schema(description = "PAN, 14-19 numeric characters", example = "2222405343248877", pattern = "^[0-9]{14,19}$")
  @JsonProperty("card_number")
  private String cardNumber;

  @Schema(description = "Expiry month, 1-12", example = "4", minimum = "1", maximum = "12")
  @JsonProperty("expiry_month")
  private int expiryMonth;

  @Schema(description = "Four-digit expiry year, must be in the future", example = "2030")
  @JsonProperty("expiry_year")
  private int expiryYear;

  @Schema(description = "ISO 4217 currency code; supported values are EUR, GBP and USD", example = "GBP")
  private String currency;

  @Schema(description = "Amount in minor currency units, integer", example = "1050", minimum = "0")
  private int amount;

  @Schema(description = "Card verification value, 3-4 numeric characters", example = "123", pattern = "^[0-9]{3,4}$")
  private String cvv;

  public String getCardNumber() {
    return cardNumber;
  }

  public void setCardNumber(String cardNumber) {
    this.cardNumber = cardNumber;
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

  public String getCvv() {
    return cvv;
  }

  public void setCvv(String cvv) {
    this.cvv = cvv;
  }

  /**
   * Deliberately omits cardNumber and cvv: even an accidental log of this object must not leak
   * cardholder data. Never add them here.
   */
  @Override
  public String toString() {
    return "PostPaymentRequest{" +
        "expiryMonth=" + expiryMonth +
        ", expiryYear=" + expiryYear +
        ", currency='" + currency + '\'' +
        ", amount=" + amount +
        '}';
  }
}
