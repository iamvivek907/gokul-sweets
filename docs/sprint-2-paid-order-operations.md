# Sprint 2 paid orders and branch operations

## Rollout

The backend applies Flyway migrations V165–V169 before the corresponding features can run. The existing order and payment statuses remain authoritative for existing clients. An optional `branchAcceptanceStatus` on customer order details and summaries distinguishes captured payment from acknowledgement by the branch.

| Environment variable | Default | Enable when |
| --- | --- | --- |
| `GOKUL_ORDER_ACCEPTANCE_ENABLED` | `false` | The background worker, staff inbox and intended notification channels are available. Start with one staffed branch. |
| `GOKUL_ORDER_ACCEPTANCE_POLL_MS` | `15000` | Keep the polling cadence comfortably below one third of the branch response window. |
| `GOKUL_STAFF_DEVICE_SESSIONS_ENABLED` | `false` | Secure cookie staff sessions are active and a native client has an approved credential handoff and secure storage. |

Staff with branch-management permission use **Order desk → Branch acceptance settings** to select the branch's lead, backup and manager and set its deadline. Choose three to fifteen minutes. The three-minute minimum gives each escalation stage time for the 30-second dispatch cycle and the scheduled acceptance check. The three staff must be distinct and eligible for preparation at that branch. A disabled global or branch switch stops new enrollment. Open decisions keep their deadlines, notifications and recovery rules. An assigned manager can see and resume their branch’s checkout pause from the order desk, including when new enrollment is disabled.

## Paid order flow

1. Verified capture creates one acceptance record in the payment transaction for an enrolled branch. Duplicate capture callbacks and older orders reuse their original outcome. Checkout holds are committed by the existing payment flow. For an enrolled order, the inbox shows “Payment received” until the branch accepts and sends “Branch accepted your order”.
2. The desk shows paid orders awaiting a branch decision. The inbox alerts the duty lead first, then the backup and manager at thirds of the response window. Web push targets subscribed devices. Configured staff email can also carry backup, manager and timeout alerts.
3. A branch-authorized staff member accepts, or a staff member with cancellation permission declines with a reason. Mutating requests use an idempotency key. Accept, decline and timeout serialize under the order lock. Acceptance records the named handler. Preparation lists, alarm counts and reminders wait for acceptance. KOT release still requires the preparation schedule and uses the existing print idempotency.
4. If nobody responds, the worker records the timeout, pauses new checkout at that branch and alerts the manager. It then reconciles the order in a separate transaction. After the timeout is recorded, ordinary cancellation is unavailable and the worker handles the full refund. An inventory or payment reconciliation failure can retry without undoing the branch pause. Verify an unresolved order before manually changing inventory, capacities or payment.
5. Decline and timeout use the existing cancellation, inventory, capacity and refund handling. Each refund has its own provider reference, independent of the staff request key. A captured payment stays refund pending until provider reconciliation reports its result. A successful provider response is required before presenting a completed refund.

An accepted pickup can move to another branch before preparation. The staff member needs access to both branches and permission to start preparation. Confirming the transfer records that staff member as the receiving branch’s handler and preserves the original acceptance in the audit. A same-branch time change keeps the handler.

## API and client contracts

| Endpoint | Access and behavior |
| --- | --- |
| `GET /api/admin/order-acceptance?branchId=…` | Current staff cookie, branch access and order view permission. Returns the current urgent queue and acknowledged records still awaiting preparation. |
| `POST /api/admin/order-acceptance/{number}/decision` | Branch access, CSRF and preparation or cancellation permission depending on the command. Send a UUID in `Idempotency-Key`. Reuse it for the same command after an ambiguous result. |
| `GET /api/admin/order-acceptance/branches/{id}` | Assigned managers see the checkout pause. Staff with branch-management permission can also see the enrollment policy and roster. |
| `PUT /api/admin/order-acceptance/branches/{id}` | Requires branch access and branch-management permission to update future enrollment settings. |
| `POST /api/admin/order-acceptance/branches/{id}/resume` | Assigned manager or staff with branch-management permission and branch access. Send the current `pauseToken` from branch settings after confirming staffing. The desk shows the latest timeout and confirms the token the manager reviewed. A subsequent timeout invalidates that confirmation. |
| `POST /api/storefront/delivery/orders/recover` | Looks up an earlier attempt using its original idempotency key and release proof, under the same checkout identity rules as creation retries. This read never creates a hold. It reads the reservation and payment state after acquiring the same order lock as payment initiation. |
| `POST /api/storefront/delivery/orders/retire` | Resolves the original request by its two keys and closes an unpaid hold or retires an unused key only with its server-issued price proof. An expired proof cannot start a new hold, and the cleanup worker prunes retired keys after one hour. An existing payment that still needs follow-up returns a conflict. |
| `POST /api/storefront/delivery/orders/{number}/abandon` | Releases only an unpaid reservation matched by the random release key supplied when the order was created. A payment attempt takes precedence. The request works after sign-out and returns an empty response. |
| `POST /api/admin/auth/device-sessions?branchId=…` | Existing authenticated and CSRF-verified web session with branch and order view access. Issues an opaque credential for that account and branch. Use the approved handoff for device provisioning. |
| `DELETE /api/admin/auth/device-sessions/{id}` | Revokes a device owned by the current web account. |
| `GET /api/mobile/v1/staff/session` | Bearer-authenticated native scope verification. Checks account, active branch, membership, role, permission, parent session, expiry and revocation. |
| `POST /api/mobile/v1/staff/session/renew` | Extends an active credential by up to 20 minutes with a twelve-hour cap from issue. |
| `DELETE /api/mobile/v1/staff/session` | Signs out the presenting device. Revocation is idempotent. |

The staff native login and secure device handoff are delivered by GET-17. Rider identity has a separate lifecycle under GET-28. The browser uses the existing staff cookie and CSRF contract and publishes an invalidation signal across tabs. The published signal contains no account details.

Delivery check retains the selected branch, verifies the address and map pin through existing zone rules, names unavailable cart products, and invalidates the quote when the address area, pin, date, branch or cart changes. The final confirmation still validates the price, stock and rider capacity before reserving anything. Changing the selected branch preserves the cart and prompts the customer to review it. If a successful reservation response arrives after checkout has changed or the customer has signed out, the browser requests immediate release of that order’s rider capacity and stock. The tab retains the checkout attempt for its original account across reloads without storing the address or contact details. Recovery reuses the original reservation and checks current account ownership after re-verification. Edited address or window details cannot replace an unresolved attempt without explicitly releasing it first. Any existing payment that needs follow-up stays on the payment or order status flow. After a reservation is released or found closed without an unresolved payment, checkout shows the outcome even if no windows are visible. When the last area check still matches the current checkout, it restarts availability using the most recently submitted check, including one still running, so the customer can choose a fresh window. The active page retains the map pin only in memory. It cancels availability requests and discards the pin used by automatic refresh when the customer identity is rechecked. A different account or sign-out clears the previous account’s address fields. Leaving checkout for browser history clears those fields before the page can be restored. Back or Forward rechecks the session before showing the address form. An authenticated checkout also hides private details while the app is backgrounded and rechecks on return. The identity response carries saved addresses for that same verified session. Checkout removes the address book when the verified account changes and rechecks on return even if the app was backgrounded during initial identity discovery. Initial session discovery and a same-account foreground check leave a public availability check in progress. If there is no current area check, the customer can enter their area again. The scheduled expiry still releases the reservation if the browser never receives the order reference or the release request cannot reach the server.

## DEV acceptance checks

- Verify the previous pickup flow with both switches OFF. Check capture, scheduling, ticket printing and Ready on a legacy order.
- Enable enrollment in one DEV branch. Replay a verified capture and make two competing decisions. Check the single outcome, named staff handler and duplicate-safe KOT.
- Disable the lead device, then ignore the backup. Check target and timing of each alert, manager visibility, branch pause and reservation release. Test an ambiguous refund provider response and later reconciliation.
- Verify saved address use, manual entry, denied location, outside coverage, unavailable items, closed branch and branch change while a request is in flight. Confirm the reserved price remains authoritative.
- Verify logout in a second browser tab, device revocation, wrong-branch claims, staff role changes and expiry. Verify a mobile bearer credential is rejected by browser-only admin routes.
