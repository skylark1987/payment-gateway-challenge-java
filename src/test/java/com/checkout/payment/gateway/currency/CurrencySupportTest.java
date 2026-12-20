package com.checkout.payment.gateway.currency;

import static org.assertj.core.api.Assertions.assertThat;

import com.neovisionaries.i18n.CurrencyCode;
import org.junit.jupiter.api.Test;

/** Unit tests for ISO 4217 resolution and the payable-currency filter. */
class CurrencySupportTest {

  @Test
  void findsStandardCurrency() {
    CurrencyCode currency = CurrencySupport.find("GBP").orElseThrow();

    assertThat(currency).isEqualTo(CurrencyCode.GBP);
    assertThat(currency.getNumeric()).isEqualTo(826);
    assertThat(currency.getMinorUnit()).isEqualTo(2);
  }

  @Test
  void findsCurrenciesWithDifferentMinorUnits() {
    assertThat(CurrencySupport.find("JPY").orElseThrow().getMinorUnit()).isZero();
    assertThat(CurrencySupport.find("KWD").orElseThrow().getMinorUnit()).isEqualTo(3);
  }

  @Test
  void rejectsUnknownAndNullCodes() {
    assertThat(CurrencySupport.find("ZZZ")).isEmpty();
    assertThat(CurrencySupport.find(null)).isEmpty();
  }

  @Test
  void rejectsNonPayableIsoEntries() {
    assertThat(CurrencySupport.find("XXX")).isEmpty();
    assertThat(CurrencySupport.find("XAU")).isEmpty();
    assertThat(CurrencySupport.find("BOV")).isEmpty();
  }
}
