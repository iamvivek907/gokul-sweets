# Sprint 6 pilot

## GET-34 · Rolling rider matching

The existing scheduler passes fresh, eligible rider and order inputs to the bounded fleet solver.
It keeps prior commitments mandatory for replacement offers, and continues to respect
declines, locks, loading limits, prep times, food holds and customer windows.

The solver chooses the most feasible orders first. When two sets serve the same number of
orders, it protects the earliest safe pickup cutoff first. Orders with the same cutoff and deadline
share an urgency group. The estimate uses the tighter of
the food hold limit and promise deadline less a direct travel and handover allowance. Each
group still has to pass actual route timing. For equally urgent assignments, the solver compares
incremental cost, then recent estimated payout, then reliance on forecast rider availability.
Order IDs, rider IDs and stable subset order settle remaining ties. The branch-wide road
routing confidence still controls whether estimates can be used for offers.

## GET-36 · Daily delivery economics

Delivery Dispatch shows the daily report to staff with report access to the selected branch.
Promise and contribution rows are grouped by the promised day in Asia/Kolkata. Completed
rider trips belong to the day of their last recorded delivery. Jobs and actual time include
grouped and manual assignments with custody records. Forecast and net rates cover grouped
trips with planned payout and distance. Rider wait, deadhead and return are included in the
payout model, and net earnings deduct the configured vehicle cost from planned distance.

`gokul.delivery.economics.rider-vehicle-cost-per-km` defaults to INR 3. Estimates are
for pilot comparison and are separate from payroll. Contribution uses the quote cost
snapshot, a recorded journey cost when available and the provider-confirmed refunded
amount. Paid cancellations with cost snapshots contribute to financial totals. Delivery and
promise counts exclude cancellations. Partner deliveries appear separately and use the recorded
partner completion audit for promise timing. When actual partner journey cost is absent,
the quote estimate is used. Missing timestamps and missing cost snapshots are surfaced,
and missing observations yield an unavailable rate.

## GET-38 and GET-47 · Order help and support cases

DEV defaults to customer support enabled after Flyway applies migrations V187–V189.
An explicit `GOKUL_FEATURES_CUSTOMER_SUPPORT` value overrides the default. Other environments
remain opt-in. Verified customer identity is required. Turning the flag off hides the entry
points and closes case APIs without removing history.

- Profile leads to My issues. Get help on the order timeline opens an existing case or
  prepares a form for the order. The server checks verified ownership again before
  opening or linking a case. Urgent branch calling stays available. The order page
  uses the existing reorder dialog and rechecks the current branch, menu, stock and price
  before continuing to checkout.
- The browser retains the create attempt key and a fingerprint of the submitted fields per
  verified account in session storage. Recovering the matching case through its history clears
  the original attempt or a retry key the server linked to an existing case. A changed submission
  starts a new attempt.
  The server serializes attempts under that verified subject and remembers attempts that
  recovered an existing case. A duplicate request returns the same case reference.
- The Admin inbox scopes order cases to their branch. The owner can route general cases
  to a branch. Staff can claim, reply, add an internal note, resolve, or reopen a case.
  Customer reopening and staff actions use the stored version to detect stale screens.
  If another case for the same order is open, a reopen returns a conflict and directs the user
  to continue in the open case. A customer reply or reopen records a generic alert for the
  assigned staff member. It appears in Staff notifications and uses the existing Staff browser
  push opt-in. Push delivery requires a registered browser and the Staff alerts feature.
  When an existing registration reconnects after sign-out or session expiry, it can catch up on
  the latest unread alert per case still waiting on the same assignee.
  The navigation badge shows assigned cases waiting for staff action.
- The backup queue shows overdue urgent cases. Configure the urgency target through
  `gokul.customer-support.backup-after-minutes` (default 30). Customer notifications
  use generic copy and a case link, and the case endpoint rechecks ownership.
  Staff notes remain server-side in the staff audit. Support status never changes
  cancellation, payment or refund status.

DEV acceptance still requires a verified test account, two branches, an order with a
confirmed partial refund and a controlled rider-trip replay. Check Hindi and English
mobile screens, lost-response case recovery, queue isolation, the customer notification
deep link, and both rollout flag states. Check the business-day report against custody
and payment records before treating the pilot estimates as operational figures.
