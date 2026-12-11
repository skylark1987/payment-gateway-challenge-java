package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.PaymentRecord;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/** Verifies the payment record round trip in H2, including the encrypted PAN field. */
class PaymentsRepositoryTest {

  private EmbeddedDatabase database;
  private PaymentsRepository repository;

  @BeforeEach
  void setUp() {
    database = new EmbeddedDatabaseBuilder()
        .setType(EmbeddedDatabaseType.H2)
        .generateUniqueName(true)
        .addScript("classpath:schema.sql")
        .build();
    repository = new PaymentsRepository(new JdbcTemplate(database));
  }

  @AfterEach
  void tearDown() {
    database.shutdown();
  }

  @Test
  void storesAndReadsEveryField() {
    UUID id = UUID.randomUUID();
    PaymentRecord record = new PaymentRecord(id, PaymentStatus.DECLINED, "",
        8877, "ciphertext-not-the-pan", 4, 2030, "GBP", 1050);

    repository.add(record);

    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.id()).isEqualTo(id);
      assertThat(stored.status()).isEqualTo(PaymentStatus.DECLINED);
      assertThat(stored.authorizationCode()).isEmpty();
      assertThat(stored.cardNumberLastFour()).isEqualTo(8877);
      assertThat(stored.encryptedCardNumber()).isEqualTo("ciphertext-not-the-pan");
      assertThat(stored.expiryMonth()).isEqualTo(4);
      assertThat(stored.expiryYear()).isEqualTo(2030);
      assertThat(stored.currency()).isEqualTo("GBP");
      assertThat(stored.amount()).isEqualTo(1050);
    });
  }

  @Test
  void unknownIdIsEmptyAndReAddingByIdReplacesTheRecord() {
    UUID id = UUID.randomUUID();
    assertThat(repository.get(id)).isEmpty();

    repository.add(record(id, "cipher-1", 100));
    repository.add(record(id, "cipher-2", 200));

    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.encryptedCardNumber()).isEqualTo("cipher-2");
      assertThat(stored.amount()).isEqualTo(200);
    });
  }

  private PaymentRecord record(UUID id, String encryptedPan, int amount) {
    return new PaymentRecord(id, PaymentStatus.AUTHORIZED, "auth-code", 8877,
        encryptedPan, 4, 2030, "USD", amount);
  }
}
