# 0006 — Encrypt stored PAN with AES-GCM; never store CVV

- Date: 2026-12-10
- Status: Accepted

## Context

Payment records are persisted in embedded H2 (ADR-0002), so this is effectively durable for the
life of the process. Storing a full PAN in the clear would pull the whole service into PCI DSS
scope. Storing nothing at all (last four only) is the smallest footprint, but then a later
dispute/reconciliation flow cannot identify the exact card.

## Decision

Store the PAN as **AES-256-GCM ciphertext** in `PaymentRecord.encryptedCardNumber` via
`util/CardDataCipher`; that ciphertext is what `PaymentsRepository` writes to
`payments.encrypted_card_number`:

- 32-byte key supplied by `PAYMENT_CARD_ENCRYPTION_KEY`; a dev default exists for local runs only.
- Fresh random 12-byte nonce per encryption, prepended to the ciphertext and stored in the same
  Base64 string — no separate nonce field, and no nonce reuse.
- 128-bit authentication tag, so tampering or a wrong key fails decryption instead of returning
  corrupted data.
- `cardNumberLastFour` stays in the clear for display; the API path never decrypts.

**CVV is still never stored.** PCI DSS forbids retaining sensitive authentication data after
authorization, encrypted or not. Field encryption does not relax that rule.

Decryption is exposed only through `PaymentGatewayService.getCardNumberForReconciliation(id)`, an
internal helper with **no controller mapping**. Emitting a decrypted PAN over HTTP would undo the
benefit of encrypting it at rest.

## Consequences

- The stored record is safe to dump/log at the field level: a raw PAN never appears, and the last
  four alone is not a usable card number.
- Every decrypt is a deliberate, single call site that can be audited later.
- This is **single-key** field encryption. A production system should use envelope encryption
  (per-record data keys wrapped by a KEK in KMS/Vault) so keys can be rotated without re-encrypting
  every record, plus key rotation, least-privilege access and audit logging of decrypts.
- Embedded H2 is still in-memory and lost on restart; encryption does not change durability.
  Pointing the same repository at a shared database is a deployment decision (ADR-0002).
- A static key shared by all records means all records must be re-encrypted on rotation; acceptable
  for an exercise, not for production.
