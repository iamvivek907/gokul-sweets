# Operations API contracts for Staff and Rider (GET-12)

Status: proposed contract for GET-14 onward. The current web clients and APIs remain in service. See [the Sprint 1 baseline](sprint-1-dev-baseline.md) for the verified starting point.

## Authority and transitions

| Domain | Transition | Actor and invariant |
| --- | --- | --- |
| Checkout | Draft → payment pending → verified paid or failed/expired | The server owns price, mode, stock and window holds. A verified provider response applies to its payment attempt. An uncertain network response stays recoverable. A late capture follows payment reconciliation. |
| Staff acceptance | Awaiting branch → accepted, declined or timed out | A paid eligible order creates one pending decision. Branch-scoped staff commands and the deadline worker compete against the same version. An already-decided order returns current state without a duplicate effect. Scope by branch and order ownership on the server. |
| Kitchen | Accepted → preparing → ready | Existing order and KOT services remain authoritative. Enrolled orders enter the kitchen when accepted and due under existing scheduling rules. Earlier orders continue on the legacy path. Printer or device acknowledgement does not accept an order. |
| Rider offer | Pending → accepted, declined, expired or withdrawn | Only the target on-duty rider may accept an unexpired offer. Assign in one transaction, with at most one active order and one queued pickup per rider, one outstanding offer per rider, and one active assignment per delivery. |
| Parcel custody | Ready → collected → delivered, or verified transfer/return | Collection is required before customer status becomes Out for Delivery. Do not reassign a collected parcel based on a stale location or a silent device. Dispatcher records the proof and authorizes exceptions. |
| Refund | Requested → pending → verified refunded or failed | Use existing refund reconciliation. Customer wording tracks verified financial status. Support replies and device events do not change money state. |

## Access and session boundaries

| Principal | Scope | Access |
| --- | --- | --- |
| Customer | Own verified orders or current authorized guest-order workflow | Order snapshots and allowed checkout/customer actions. Reauthorize notification deep links. |
| Branch staff | Authorized branch plus existing action permissions | Staff queue, accept/decline and kitchen operations as permitted. Treat web and Staff mobile as clients of the same command service. |
| Rider | Own on-shift device and assigned order/offer | Offer decision, approved trip details and custody actions. A notification alone grants no access. Limit customer address and contact to the active authorized job. |
| Dispatcher/owner | Assigned branches or explicit wider grant | Override or close operational exceptions with reason and audit trail. Preserve existing authorization for financial actions. |
| Internal worker | Dedicated service boundary, no end-user session | Apply due deadlines with the same state predicates, write a durable audit outcome and schedule reconciliation work. |

Keep customer and staff web authentication compatible. Define a separate revocable native device session for each role/app in GET-24 and GET-28. Store native credentials using the platform's protected storage; never include them in a URL or notification. Server enforces expiry, current scope and per-device revocation. A refresh, reinstall, device switch or login renewal cannot restore an invalid offer or reset a deadline.

## Proposed versioned interface

New native operations use an explicit versioned API; examples here describe proposed payloads, not endpoints exposed in Sprint 1. Thin controllers should call existing domain services and shared transaction boundaries rather than duplicating logic. Use UTC ISO 8601 instants for wire times. Business schedule grouping continues to use Asia/Kolkata.

| Method and proposed route | Meaning |
| --- | --- |
| GET /api/v1/staff/branches/{branchId}/queue | Branch-scoped snapshot with version and server time. Return actionable deadlines and active kitchen state. |
| POST /api/v1/staff/branches/{branchId}/orders/{orderRef}/decision | Accept or decline with expected version and Idempotency-Key. A decline includes the validated reason code. |
| GET /api/v1/rider/work | Rider-scoped snapshot of active trip, queued pickup and current offer. |
| POST /api/v1/rider/offers/{offerRef}/decision | Accept/decline by target rider with expected version and Idempotency-Key. Server decides expiry even if phone clock differs. |

Illustrative staff decision:

```http
POST /api/v1/staff/branches/1/orders/test-order/decision
Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000
Content-Type: application/json

{"action":"ACCEPT","expectedVersion":7}
```

```json
{
  "reference": "test-order",
  "decision": "ACCEPTED",
  "version": 8,
  "serverTime": "2026-12-06T12:50:00Z"
}
```

Use a stable action reference. Repeating the same key and scoped command retrieves the stored outcome; reuse with a different payload returns conflict. A stale version or expired offer returns a machine-readable error and, where authorized, enough state to refresh. Keep validation, expired session, role denial, unavailable dependency and state conflict distinct. Use an opaque correlation reference instead of logging raw payloads or credentials.

```json
{
  "code": "OFFER_EXPIRED",
  "message": "This offer has expired.",
  "requestId": "test-request",
  "currentVersion": 8
}
```

A lost response triggers a fresh authorized snapshot before retry. Clients preserve their local action reference through refresh; they do not replay a sensitive command after identity changes. Poll or resume from a known snapshot, applying updates only if their versions are newer. Push carries a minimal event type, opaque reference and app route. Exclude full address, phone, payment details, personal notes, tokens and GPS from push and routine diagnostics. Deduplicate effects by recipient/action and persist events with the business change.

## Migration and rollback sequence

1. Ship additive, independently reviewed migrations. Existing unpaid and paid orders retain their state and handling. Backfill only what the new workflow explicitly requires.
2. Deploy compatible backend readers and mobile/web client changes. Keep new behavior disabled per branch and enroll only orders created for the guarded workflow.
3. Test both enabled and disabled flows in DEV, including old clients, duplicate callbacks, concurrent accepts, near-deadline decisions, refunds after late capture and branch isolation.
4. If the new path needs to stop, disable enrollment/auto-offers and retain logic needed to complete accepted, paid, collected or refund-pending work. Keep partner/manual fallback and handoff audit available.

Use the existing [Java documentation rules](../backend-maintainability.md). Update JavaDoc on implementation commits for authorization, persisted state, idempotency, locking and failure behavior. Follow the [release handoff](../release-handoff.md).
