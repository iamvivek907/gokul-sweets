# Grouped delivery dispatch

## Design and configuration

The existing delivery pilot remains available. Enable grouped trips separately with
`GOKUL_DELIVERY_TRIPS_ENABLED=true` after DEV validation, and `GOKUL_DELIVERY_TRIPS_AUTO_ENABLED=true`
only after staff rehearse trip offers and handoffs. Both default off. The existing delivery pilot
and economics features must also be enabled.

Store verified delivery pins only after order creation, separately from public order summaries.
Provide branch coordinates and roster availability for the intended service windows. An approved
rider shares current foreground location only during an active shift. An old location (over two
minutes) cannot qualify for matching. Paused, stale, suspended and revoked devices cannot receive
new assignments. A phone logged out online has its credential revoked and requires reapproval.
A disconnected phone becomes stale; the supervisor can revoke it immediately from the portal.

Set `GOKUL_DELIVERY_ROUTING_URL` to a trusted OSRM-compatible driving table service that supports
duration and distance annotations. The service receives coordinates only, and must be approved
for the branch's customer location data. The default is empty. A missing or failed routing provider
uses clearly labelled conservative straight-line-based road estimates for previews. Automatically
offering estimated routes requires the explicit DEV setting `GOKUL_DELIVERY_TRIPS_ALLOW_ESTIMATES=true`
(default false). Production requires a validated road matrix, calibrated uncertainty and actual
device rehearsals. No external route service is provisioned by this change.

The optimizer evaluates every feasible permutation of one to three stops in a bounded horizon
of up to 12 candidate orders and 20 riders. For each rider/subset it keeps the lowest scoring
sequence. A bitmask dynamic program selects mutually exclusive trips, maximizing served orders,
then earliest service-window priority, then minimizing the planning score. The result is exact
within the supplied bounded candidates and model. Future orders and actual traffic remain uncertain.
A busy rider may receive a future offer when the projected return permits the departure. Live
location updates recalculate remaining confirmed trip ETAs without changing stop order.

Readiness uses staff's known estimate or the conservative window-based fallback. Only accepted
paid orders enter the plan, and customer window ends provide the conservative delivery deadline.
Capacity uses item/package units and weight estimates; validate packaging with staff. Configurable
defaults are 12 units per rider and 10 minutes maximum ready hold. Set
`GOKUL_DELIVERY_TRIPS_PACKAGE_CAPACITY` and `GOKUL_DELIVERY_TRIPS_MAX_READY_HOLD_MINUTES` for the
shop's actual packaging and product handling policy. The branch-wide hold limit must be set
conservatively for its most sensitive product. Per-product holding policies and trained preparation
forecasts are later refinements.

The optional `GOKUL_DELIVERY_TRIPS_PREDICTIVE_HOLD=true` uses a bounded historical delivery
frequency heuristic to consider brief discretionary batching waits; it defaults off. It will not
extend a customer's deadline or configured holding limit. Calibrate against observed demand
before enabling. The cost score combines configurable example base/per-stop/per-km and wait
coefficients with customer wait and recent workload. These are planning estimates, not payroll
or a promise of rider earnings. Set the base, per-stop, per-km and wait coefficients through
`GOKUL_DELIVERY_TRIPS_BASE_PAYOUT`, `GOKUL_DELIVERY_TRIPS_PER_STOP_PAYOUT`,
`GOKUL_DELIVERY_TRIPS_PER_KM_PAYOUT` and `GOKUL_DELIVERY_TRIPS_WAIT_PER_MINUTE`.
The portal and rider app display the estimated rider payout, separately from the optimizer’s planning score. Actual payroll reconciliation is a separate workflow.

## Workflow

1. Dispatch board lists grouped trips, route source, estimates and orders requiring attention.
   Optimize to preview; offer to recompute and reserve the selected trips. Automatic planning
   is separately controlled. An isolated scheduled worker refreshes ETAs, expires and releases
   invalid uncollected trips, and replans eligible branches. Provider latency cannot delay the
   staff acceptance scheduler.
2. The rider app shows own offers, stop sequence and estimated times. Accept or decline the
   complete trip. Offers expire after 45 seconds, release the order reservations, and avoid
   immediately repeating a refused/expired offer to the same rider. The app polls while active;
   background arrival and sound require physical testing and further rider notification support.
3. Staff sees the grouped pickup list. Confirm all pickups on the branch dispatch desk after
   all packages are ready. Existing staff order transitions and permissions perform the
   dispatch in a transaction, checking current rider eligibility and the whole group's readiness.
4. The rider sees only destinations of accepted trips. Confirm each delivered stop; existing
   loyalty and customer notification effects run once for the delivered transition. Customer
   order detail exposes only its own estimated arrival. A changed route ETA does not change
   the promised window.
5. Release an uncollected trip from the desk or on revoked/stale rider presence and replan;
   active in-transit trips remain with their original rider until manually resolved/exception
   handling. Existing pilot exception and customer contact procedures continue. A rider may
   have one active trip and one future pending trip. Unique order reservations and ordered
   database row locks prevent duplicate offers and conflicting manual assignments.

## Verification

The repeatable simulation covers the five-order scenario, hard deadlines, tight holding limits,
capacity, busy riders, unreachable roads and eligibility. PostgreSQL integration tests verify
offers, repeated acceptance, grouped assignment, stale/revoked rider dispatch rejection and
release. Browser tests exercise shared checkout claims across windows. Real-device GPS,
live routing, signed push, offline/locked-device behavior, actual delivery costs and kitchen
rehearsal remain DEV release gates. Recalibrate planning coefficients against observed outcomes.
