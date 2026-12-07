# Sprint 1 DEV baseline (GET-11)

Baseline repository: `dev` at `49c31f67f0043c1d09be884632aeb795956cb588`, checked 6 December 2026 IST. The DEV deployment's commit SHA was not exposed by the public endpoints. No live orders, staff actions or payments were submitted.

## Observed DEV behaviour

- `https://dev.gokulsweets.in/`, DEV health, public storefront features, customer identity settings and branch listing returned HTTP 200.
- The observed DEV response enabled Customer Home V2, the pre-home intent gateway, branch experience, accepted checkout quotes, truthful tracking, delivery locality checks and delivery checkout. Draft storefront changes require reviewing the effective gateway setting after deployment.
- Branch 1 was active and operational. Branch 2 was active and non-operational. The first branch's public menu included Sweets, Thali, Namkeen & Chips, Biscuits and Chocolates & Confectionery. Actual eligibility remains controlled by branch and product availability.

## Existing contracts and compatibility

| Area | Existing behaviour and implementation anchor | Verification |
| --- | --- | --- |
| Pickup and checkout | OrderController owns quote, create and order status. Existing cart, branch, stock and pickup scheduling restrictions remain authoritative. Payment-in-progress still refers to the original order. | Synthetic checkout and kitchen browser smoke passed at phone and desktop widths. |
| Payment | PaymentController and PaymentStatusService verify the attempt and reconcile returns, including late status. A future staff decision is separate from financial verification. | Payment recovery and polling unit tests passed. Synthetic payment history and restoration passed at 390px and 1280px. |
| Kitchen | Existing order board, KOT and AdminOrderWorkflowService operate on the current order states. New acceptance is a guarded policy for enrolled orders, leaving existing paid orders completable during rollout. | Synthetic checkout/KOT smoke and kitchen action unit tests passed. Physical printer smoke remains pending. |
| Staff notifications | StaffAlertsController owns branch-scoped alert settings, list, read and subscription routes. Installed kitchen agent is independent of the browser. | Synthetic native-alarm controls, permissions and health passed at 390px and 1280px with flags on and off. Real station and phone delivery remain pending. |
| Dispatch | AdminDeliveryDispatchController and DeliveryDispatchPilotService provide branch-scoped roster, availability, assignment and outcome paths. Assignment locks a ready delivery order and capacity rows. | Source review complete. Authenticated DEV assignment, rider handoff and sandbox delivery remain pending. |

Local frontend test references: `paymentRecovery.test.cjs`, `paymentPolling.test.cjs`, `kitchenActions.test.cjs`, `customerThemeContract.test.cjs` (16 passing), plus `simple-checkout-kitchen.browser.mjs`, `payment-return-history.browser.mjs` and `native-kitchen-alarm.browser.mjs` (passing against a built frontend with mocked API responses). The production frontend build printed an existing Next.js security advisory and completed on retry.

Nine focused Java tests passed across PaymentStatusLateSuccessTest and DeliveryDispatchPilotServiceTest after using the local test JVM's Mockito agent explicitly. StaffOrderAlertsIntegrationTest could not initialize in the initial local environment and is not counted as passing. Use the existing CI workflow and a scoped authenticated DEV rehearsal with test payment and physical devices before enabling the paid pilot. Validate expiry/late-capture recovery against a sandbox provider in that rehearsal.

## Sprint handoff

- GET-12 owns the new state, authority and wire contract proposal.
- GET-13 owns the native scaffold, independent of web and backend build roots.
- GET-20 owns storefront simplification and category entry.
- Use one focused PR per story against current `dev`. No schema or deployed feature flags were changed during the baseline audit. The [operations contract PR](https://github.com/iamvivek907/gokul-sweets/pull/294) describes later feature work.
