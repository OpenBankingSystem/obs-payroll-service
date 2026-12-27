# Automatic payment drafts

Payroll finalization persists employee salary payment instructions and three
aggregated tax payment instructions in its own transaction/outbox. Positive amounts
create one net salary draft per employee and PIT, military levy and employer ESV
drafts. Advance payments reduce the salary amount. Zero amounts must not create a
payment. Tax bank recipients, IBANs, tax IDs, actual recipient bank names and applicable
budget codes are configured on the payroll project; they are not invented from tax rates.

The DDD port `PaymentGateway` exposes only `create(PaymentDraftInstruction)` and
`read(clientId, paymentId)`. `PaymentDraftInstruction` contains an immutable payment
snapshot, stable UUID idempotency key, project/run/line reference IDs, kind, source
account, recipient name/tax ID/IBAN/bank name, integer UAH amount, document date,
purpose and optional budget code. The adapter creates a `DOMESTIC` `UAH` payment
with IBAN-derived MFO, actual supplied bank name, natural-person/company recipient
type, stable document number, and structured tax code `101` for the three tax kinds.
Budget codes and Treasury recipient details must be independently verified for the
payer's location and payment purpose. The current domestic contract requires
recipient numeric tax identification; a documented passport alternative needs an
explicit future payment contract extension rather than a substitute tax number.

`GrpcPaymentGateway` calls the narrow `CreatePayrollDraft`/`ReadPayrollDraft` RPCs
from the versioned Payment consumer contract. It authenticates with mTLS and uses
bounded deadlines. It does not pass or store a corporate user token. Unconfigured
or unavailable dependencies fail closed, so committed jobs remain observable and
can be retried without creating duplicate drafts. The stable key and complete
instruction must remain unchanged when retrying an ambiguous response.

Configure:

| Payroll setting | Value |
| --- | --- |
| `payroll.payment.address` | Payment service host:port |
| `payroll.payment.certificate` | Payroll client certificate PEM path |
| `payroll.payment.private-key` | Payroll private key PEM path |
| `payroll.payment.ca` | CA PEM path authenticating Payment service |
| `payroll.payment.deadline-ms` | 100..30000; default 5000 |

Assign the payroll certificate one SPIFFE URI SAN and add that exact identity to
Payment service `PAYMENT_PAYROLL_CREATORS`. Payment service's own Account dependency
certificate also needs Account service machine reader permission. The payroll role
must remain disjoint from Payment delegated clients, signers, bank callback workloads
and backoffice readers. The Payment migration persists payroll source references and
client/workload-scoped idempotency receipts, with concurrency protection across replicas.

A created draft has external payment ID, revision and state. Payroll stores those
references; Payment service owns their state and revision. A retry replays the
original creation receipt. Explicit refresh through `ReadPayrollDraft` reads the
current state and revision. Only the creating payroll workload and the same client
can read that reference through this API.

Automatic creation stops at `DRAFT`. An authorized person must run the existing
Payment readiness/account/limit validation, and a separate signer authorizes the
exact content hash and revision. Submission then uses the existing authorized
payment workflow. Payroll has no sign, readiness, submit or bank callback capability.
Payment creation by itself is never evidence that a salary has been paid.

`GrpcPaymentGatewayIntegrationTest` verifies the real mTLS consumer contract,
salary fields, all three tax kinds, stable reference mapping, authoritative bank
name propagation, external revision reads and failed dependencies. Payment service
runtime tests additionally exercise real PostgreSQL 18, concurrent duplicate
creation, foreign/blocked account rejection, cross-client and unrelated-payment
read denial, unsupported payment type rejection and signing/submission isolation.
