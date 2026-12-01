package com.checkout.payment.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.BankPaymentResponse;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** End-to-end checks that a valid signed JWT is required before the controller runs. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "payment.security.enabled=true")
class SecurityIntegrationTest {

  private static final String VALID_CARD = "2222405343248877";

  @Autowired
  private MockMvc mvc;

  @MockBean
  private BankClient bankClient;

  @MockBean
  private JwtDecoder jwtDecoder;

  @BeforeEach
  void setUp() {
    when(jwtDecoder.decode(anyString())).thenAnswer(invocation -> {
      String token = invocation.getArgument(0);
      if ("bad-token".equals(token)) {
        throw new BadJwtException("unknown test token");
      }
      return Jwt.withTokenValue(token)
          .header("alg", "none")
          .issuedAt(Instant.now())
          .expiresAt(Instant.now().plusSeconds(3600))
          .build();
    });
  }

  @Test
  void missingBearerTokenReturns401WithoutCallingBank() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body()))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("X-Request-ID", not(emptyString())))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

    verify(bankClient, times(0)).authorize(any());
  }

  @Test
  void invalidBearerTokenReturns401() throws Exception {
    mvc.perform(post("/payment")
            .header("Authorization", "Bearer bad-token")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
  }

  @Test
  void validTokenAuthorizesPayment() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    mvc.perform(post("/payment")
            .header("Authorization", "Bearer token-a")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"));
  }

  @Test
  void anyAuthenticatedCallerCanReadThePayment() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));
    String response = mvc.perform(post("/payment")
            .header("Authorization", "Bearer token-a")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    String id = JsonPath.read(response, "$.id");

    mvc.perform(get("/payment/" + id).header("Authorization", "Bearer token-b"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id));
  }

  private static String body() {
    return """
        {
          "card_number": "%s",
          "expiry_month": 4,
          "expiry_year": 2030,
          "currency": "GBP",
          "amount": 1050,
          "cvv": "123"
        }
        """.formatted(VALID_CARD);
  }
}
