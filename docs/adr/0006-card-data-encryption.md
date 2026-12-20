# 0006 — Encrypt stored PAN and CVV with AES-GCM

- Date: 2026-12-10
- Status: Accepted

## Context

Payment records are persisted in embedded H2 (ADR-0002), so this is effectively durable for the
life of the process. Storing a full PAN in the clear would pull the whole service into PCI DSS
scope. Storing nothing at all (last four only) is the smallest footprint, but then a later
dispute/reconciliation flow cannot identify the exact card.

## Decision

Store the PAN as **AES-256-GCM ciphertext** in `payments.encrypted_card_number` via
`util/CardDataCipher`. `PaymentsRepository.begin` writes it once with the reservation
`RequestSnapshot`, before the bank call; `PaymentRecord` no longer carries the PAN:

- 32-byte key supplied by `PAYMENT_CARD_ENCRYPTION_KEY`; a dev default exists for local runs only.
- Fresh random 12-byte nonce per encryption, prepended to the ciphertext and stored in the same
  Base64 string — no separate nonce field, and no nonce reuse.
- 128-bit authentication tag, so tampering or a wrong key fails decryption instead of returning
  corrupted data.
- `cardNumberLastFour` stays in the clear for display; the API path never decrypts.

**CVV is stored only as AES-GCM ciphertext in the reservation snapshot** (`payments.encrypted_cvv`),
so a background worker can rebuild the bank request for a timeout retry without the client present.
PCI DSS forbids retaining sensitive authentication data after authorization even encrypted, so this
is a deliberate relaxation for this in-memory exercise; a production system would use a short-lived,
audited store instead. The PAN is encrypted exactly once at reservation and that ciphertext is the
single copy written to `payments.encrypted_card_number` — no second GCM pass and no duplicate PAN
field on `PaymentRecord`.

Decryption happens in memory only when rebuilding a bank request for a worker retry. There is no
service method or endpoint that returns a decrypted PAN to a caller; emitting one over HTTP would
undo the benefit of encrypting it at rest.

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
