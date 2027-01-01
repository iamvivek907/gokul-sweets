# Grouped delivery dispatch

## Design and configuration

The existing delivery pilot remains available. Enable grouped trips separately with
`GOKUL_DELIVERY_TRIPS_ENABLED=true` after DEV validation, and `GOKUL_DELIVERY_TRIPS_AUTO_ENABLED=true`
only after staff rehearse trip offers and handoffs. The declared DEV environment can enable these
through its mobile enrollment defaults; set explicit overrides when staging a rollout. The existing delivery pilot
and economics features must also be enabled.

Store verified delivery pins only after order creation, separately from public order summaries.
Provide branch coordinates and roster availability for the intended service windows. An approved
rider shares current foreground location only during an active shift. An old location (over two
minutes) cannot qualify for matching. Paused, stale, suspended and revoked devices cannot receive
new assignments. A phone logged out online has its credential revoked and requires reapproval.
A disconnected phone becomes stale; the supervisor can revoke it immediately from the portal.

Dispatch reuses the existing verified private Valhalla road-routing configuration when
`GOKUL_DELIVERY_ROUTING_URL` is empty. It checks the walking connections to the original
destination and rider pins, and never offers routes with unverified access. An explicitly
configured OSRM-compatible driving table service remains an override for existing installations.
Only send coordinates to an approved private provider. The URL examples below are **documentation
placeholders**, not live endpoints, and must not be deployed.

```dotenv
# Examples only; do not replace a working deployment's values.
GOKUL_DELIVERY_TOPOLOGY_ENABLED=true
GOKUL_DELIVERY_TOPOLOGY_WORKER_ENABLED=true
GOKUL_DELIVERY_VALHALLA_URL=http://valhalla.internal.example.invalid:8002
GOKUL_DELIVERY_VALHALLA_COSTING=motor_scooter
GOKUL_DELIVERY_VALHALLA_DATASET=<operator-reviewed-dataset>
GOKUL_DELIVERY_VALHALLA_PROFILE_VERIFIED=false
# Verify against real rider journeys before setting true.
# Leave empty to reuse verified Valhalla:
GOKUL_DELIVERY_ROUTING_URL=
# Optional override example (not a real endpoint):
# GOKUL_DELIVERY_ROUTING_URL=http://osrm.internal.example.invalid:5000
GOKUL_DELIVERY_TRIPS_ALLOW_ESTIMATES=false
```

A missing or failed provider permits clearly labelled conservative estimates for previews only.
Automatically offering estimated routes requires the explicit DEV setting
`GOKUL_DELIVERY_TRIPS_ALLOW_ESTIMATES=true` (default false). Production requires validated routing
and actual device rehearsals. No additional provider or paid routing service is required.

The optimizer evaluates every feasible permutation of one to three stops in a bounded horizon
of up to 12 candidate orders and 20 riders. For each rider/subset it keeps the lowest scoring
sequence. A bitmask dynamic program selects mutually exclusive trips, maximizing served orders,
then earliest service-window priority, then minimizing the planning score. The result is exact
within the supplied bounded candidates and model. Future orders and actual traffic remain uncertain.
The larger 60-order scan builds the shortlist using complete feasible route witnesses. A stop
that needs a preceding delivery keeps that dependency even if it ranks beyond the first 12.
Replacement planning reserves committed stops and a compatible expansion before other candidates.
If a deadline-first shortlist leaves fleet capacity unused, even when only one rider is
available, a second bounded solve retains its
assigned stops and adds feasible, disjoint witnesses for idle riders, then compatible expansions.
It replaces the first plan only if it serves more orders. Viable overflow is deferred, not labelled
unserviceable; neither bounded solve claims a fleet-wide optimum over all sixty orders.
A busy rider may receive a future offer only if the projected return plus the two-minute pickup
buffer fits the departure. Reservation, acceptance and background revalidation use that same
boundary. Live location updates recalculate remaining confirmed trip ETAs without changing stop
order, and synchronize return predictions with reservation and acceptance under the rider lock.
Route results computed outside locks are applied only if the GPS sample, trip revision and
ordered active destinations (including coordinates and window starts) still match under the
rider and trip locks; otherwise the next refresh recomputes the route.
Admin previews and revision comparisons do not advance the dispatch cursor. A successful
reservation restarts the scan from the earliest deadline; an empty full page advances the cursor.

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
3. Staff sees the grouped pickup list. At the branch, the assigned rider opens **Show branch
   pickup code** in the Rider app. The dispatcher matches every package label to the listed
   orders and enters the six-digit code in Delivery Dispatch. The server validates the current
   rider device, exact trip membership and whole group's readiness, then consumes the code and
   records custody in one transaction. Wrong codes are limited to five attempts per five-minute
   code. The branch code is distinct from the customer's delivery code.
   After five wrong entries the Rider app shows when a new code can be requested. For a
   code-free single-order handover, a branch supervisor must verify custody in person and
   record the reason in Admin Orders. Delivery Dispatch keeps an audit entry for the order.
4. The rider sees only destinations of accepted trips. After handing over a stop, ask the customer
   for their private four-digit delivery code and enter it to confirm the stop. Existing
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

## Review hardening and rolling revisions

Uncollected accepted trips with at least 60 seconds before pickup may be expanded by a new,
distinct offer identifier. The planner retains all previously accepted stops as mandatory,
checks the latest deadlines and holding limit, and reserves the additional stops in the
pending revision without cancelling the accepted trip. The rider sees a revised-offer label,
new stop list and estimated payout. Acceptance transfers the reservations atomically;
original-trip dispatch cancels the pending revision. If a revision fails reservation revalidation the old
accepted trip remains unchanged. Acceptance checks the current preparation estimate and pickup
grace for each still-preparing stop as well as holding time, rider eligibility and delivery window.
If the rider declines or the revised offer expires,
only newly proposed stops return to the queue; original assignments remain accepted. The
short retry cooldown applies to genuinely rejected, expired or cancelled offers, not a successful
supersession or an existing commitment copied into a declined amendment. No order
is considered picked up before explicit acceptance and atomic desk dispatch.
No changes to a collected trip are made automatically.

For a known future order the optimizer can plan a later pickup subject to the promised
deadline and configured maximum ready hold. Optional historical holding now supports a
configurable discretionary horizon (`GOKUL_DELIVERY_TRIPS_PREDICTIVE_WAIT_MINUTES`, default 2);
it requires sufficient delivery-window and ready-hold slack. Do not increase it just to
group hot food. A late-arriving order cannot retroactively join a collected trip.
Missing pins, expired deadlines and exhausted holding limits are reported separately from
the bounded dispatch candidate set, so they do not starve new orders. Busy riders whose
updated return prediction invalidates the future pickup are released and replanned;
the two-minute pickup buffer is not an additional acceptance grace. A supervisor can rescue an in-transit trip only after confirming physical custody transfer,
selecting an available rider and recording reason, compensation and revised ETAs. Completed
stops and inventory remain unchanged. The original trip is RESCUED, the remaining assignments
move atomically, and the failed rider is paused. Delivery-window starts constrain planned arrivals.

The grouped pickup API locks current trip membership and validates every order. Legacy
per-order handoff disallows a grouped assignment. Delivery completion uses a shared
terminal-effects service for admin and rider, including inventory fulfilment, loyalty,
customer notification and trip completion. The lock order is orders (ascending IDs),
rider where applicable, trip, assignment/stop; ETA refresh locks trip then stops and
never takes order/rider locks. Concurrent final stops serialize on their trip. GPS matches
use the actual sample timestamp and accuracy (100 m or better), reject aged/out-of-order
samples, and clear location on duty changes; the fix must be from the current shift.

### Rider alerts

Rider push is independent of staff alert queues. Android uses a high-priority delivery-offer
notification channel with vibration, expiry and a deep link to the approved workspace.
iOS uses APNs with the rider app topic and default sound. The durable outbox leases
unexpired offers, checks the live rider credential and sends generic notifications (no
address, pay or order information). Foreground polling reconciles the server state and
displays the offer deadline, including after tapping a notification. Server presence
and recent GPS still gate new assignments: locked/background phones do not continuously
publish location in this release. An offline/stale rider receives no new assignment,
and expired offers are released. A separate background-location rollout requires physical
Android/iPhone testing and explicit location permission.

Register the Rider DEV Android app (`in.gokulsweets.rider.dev`) in the same authorized
Firebase project as the existing FCM service account. Set the public build identifiers
`GOKUL_RIDER_FCM_APP_ID`, `GOKUL_RIDER_FCM_API_KEY`, `GOKUL_RIDER_FCM_PROJECT_ID` and
`GOKUL_RIDER_FCM_SENDER_ID` as repository variables or local build environment variables.
Set `GOKUL_RIDER_PUSH_APNS_TOPIC` to the signed rider app bundle identifier; use the existing
secure APNs key/team configuration with push enabled for that app and the correct
sandbox/production environment. Builds without provider identifiers remain usable for
foreground polling, but do not claim push is configured. Physically test locked phones,
decline, expiry, background-to-foreground transitions, sound permission, device replacement
and provider token rotation before enabling automatic dispatch.

Checkout recovery stores only an opaque claim (and delivery release proof) in IndexedDB.
The explicit recovery action verifies pickup ownership against the current account and
atomically finds or retires an unconfirmed idempotency key. A recovered pending order
is recorded before releasing the claim; a different verified account cannot read or retire
an existing account-bound key. Delivery uses the original signed release capability and
existing recovery endpoint. Older guest claims retain the bounded legacy expiry; verified
checkout claims support explicit recovery after closing the original tab.

### CR-19–CR-26 follow-up (build 4)

The prefilter now retains orders feasible after a preceding stop rather than requiring individual feasibility, using a bounded prefix search and a bulk query for rider/order eligibility. Receipt of an offer still requires a fresh on-duty GPS fix. Customer ETA is omitted when the last location, route estimate or arrival time is stale. Android's visible-shift foreground service and iOS background location indicator preserve on-duty sampling when navigating in other apps; revocation, paused/off-duty state and missing fresh data must fail closed. Signed-device rehearsals remain mandatory.

Grouped delivery completion uses a private, order-owner handover code with persisted failed-attempt limits; early confirmation before the booked window is rejected. A branch-management supervisor can confirm a delivery exception under the existing authorized order transition, with a trip event and staff actor. No customer code is exposed in rider or staff trip payloads. Guest or unverified customers who cannot obtain an owner-only code use the supervisor exception. The operation remains idempotent after successful delivery.

### Rider GPS regression on Android 8–10

Use an approved DEV rider on API 26–29 and repeat on API 30 or newer.

1. Start a shift, confirm a fresh position, and accept a test trip.
2. Disable location while the Rider app is in the background. Check that the
   process and on-duty notification survive and the accepted trip remains visible.
3. After two minutes without a fresh fix, confirm dispatch shows stale location
   and the rider cannot receive a new assignment.
4. Enable location again. Confirm a new accurate fix restores eligibility without
   reenrollment or a shift restart. Verify the original trip is still available.

### Sprint 4 pilot verification

| Jira | Check in DEV | Expected result |
| --- | --- | --- |
| GET-23 | Review a delivery near its IST window start. Change the day, branch, stock or fulfilment mode before paying. Repeat from a second time zone. | An expired or changed promise requires review. Existing paid commitments are preserved. Recover an uncertain reservation before starting checkout in another mode. |
| GET-29 | Start a shift, deny precise location, open navigation in another app, lock the phone and disconnect it. Pause and end the shift. | Matching requires a fresh sample. The Rider app shows location health separately from alert health. Pausing stops collection on the phone and the server clears the coordinates once the shift change is confirmed. |
| GET-30 | Lose the response to Accept, dispatch the trip, then retry the same decision. Check an active trip and a queued pickup, then attempt to accept an expired offer. | The decision is recorded once. A retry preserves the current assignment. The active trip stays ahead of queued pickups and the server rejects late decisions. |
| GET-31 | Open current and expired notifications, including after force-closing the app. Check sound and notification settings on both platforms. Open directions from an in-progress stop. | Notification taps reload the authenticated workspace. Expired offers cannot be acted on. Directions open only on an explicit tap and receive only the displayed address. |

Rider location becomes stale after two minutes and is ineligible for matching.
The server clears coordinates for samples older than ten minutes on its next
cleanup pass. Older clients continue to use the existing shift and jobs fields.

In-flight delivery quotes issued before deployment may require a new price
review. The new quote signature includes the promised IST window hours. Recovery
of a previously created order still uses its original checkout attempt.

Before enabling the Sprint 4 pilot, repeat these cases on the updated builds.

- Start a PhonePe delivery checkout with more than five minutes plus the configured request timeout remaining. Check that the gateway closes within the reservation. With less time remaining, confirm payment cannot open and a later window can be reviewed.
- Tap Pause or End shift while offline, force-close the app, and reopen it while still offline. Connect again and confirm the saved command reaches dispatch before location sharing can restart.
- Set the phone clock two minutes ahead and then two minutes behind. Open the Rider workspace during a live offer and confirm the countdown and decision availability follow the server deadline.

- Repeat Pause and End Shift on Android while a slow workspace refresh is running. The phone must save the stop and stop sharing immediately. If an earlier request completes, it must not clear the newer stop.
- With PhonePe selected, check a delivery window that leaves less than the provider minimum, the request timeout and one minute to reach payment. It must no longer appear as available or accept a new reservation. For an eligible window, allow time for the separate reservation and payment requests and verify that checkout still opens within the provider deadline.
- Set the device clock ahead and behind before receiving a Rider offer push. Check that the alert arrives while the provider can deliver it and tapping the alert loads live offer state.

## Sprint 5 operations and recovery

| Story | DEV check |
| --- | --- |
| GET-25 | Drop a response after payment, a staff decision or rider handover. Refresh the authorized order or workspace. A pending outcome should prompt verification of the current state before any deliberate retry. Delivery codes remain only in the handover dialog and request. |
| GET-32 | Record and reconcile a manually booked courier in Delivery Dispatch → Partner fallback. Verify pickup against the booking reference and check that the order moves to Out for delivery without a roster rider. A branch manager with delivery confirmation permission verifies proof against that reference after the delivery window opens. Check that the order moves to Delivered and the audit lists who verified each step. Release a booking before assigning a roster rider or making a replacement. Collected partner orders cannot be released from this panel. |
| GET-33 | Compare last-stop completion with the later branch return. Check the running route with fresh and stale GPS and a routing outage. The board gives a manual dispatch path when there is no road route. A customer estimate requires a fresh road calculation and rider sample. |
| GET-37 | Publish a revised kitchen readiness time on a delivery order. Open its notification on the authorized account and confirm that the booked window stays visible. Paid, accepted, ready, collected and delivered appear separately. |
| GET-39 | On the delivery exceptions panel, check missed acceptance, unassigned deliveries, custody exceptions and pending refunds. Pause new delivery checkout for one branch and confirm pickup and active order or payment recovery remain available. Review the named audit entries. |
| GET-40 | From the protected DEV workflows, decrypt the pilot archive and install both signed apps on approved devices. Upgrade in place and verify independent identities, the DEV backend and push registration. |

Delivery-only pauses apply to new reservations and are serialized with the final window hold.
An unconfirmed external booking blocks handover until staff resolves it. The existing verified
transfer flow still owns changes to collected grouped trips. Save proof codes in neither the
dispatch notes nor partner references.

The native Staff queue opens on orders that need a reply. Staff can switch to handled orders
or search both lists by order number. Each list uses 25-order pages in response-deadline order.
A page starts after the last order on the previous page, even when another operator handled or
removed that order. For high volume drills, use
more than 100 paid orders and verify the last page, order-number search and branch isolation.

Before cancelling a ready order with an active partner booking, verify and record the courier's
release in Delivery Dispatch. This preserves the reconciliation record and avoids a courier
arriving for an already cancelled order.

Partner bookings awaiting confirmation, pickup or delivery remain on the dispatch board after
their delivery date. If a second dispatcher changes a booking while the form is open, review
the latest booking before submitting a new decision. After a lost response, check the recorded
state before arranging a replacement.

## Recovery at the branch

For a ready order whose assigned rider did not collect it, choose **Rider did not collect**
and record the reason. That releases the assignment for a replacement rider or a partner.
For a collected partner order, a branch supervisor can verify a return only after the branch
has received the parcel. Record the return against the current partner reference. The order
keeps its original kitchen-ready time. If the holding limit has elapsed, the order goes to
**Preparing** and kitchen staff must prepare it afresh and mark it ready before handover. A
parcel still within its original holding limit returns to **Ready at branch**. If its limit
expires while waiting, release any booking or assignment and choose **Send back to kitchen**
in the searchable **Expired returned parcels** list in Delivery Exceptions. Staff can find an
order even if other exceptions fill the main dashboard. Each remake appears as **Fresh
preparation** on the Order Desk and queues a separate kitchen print job. The updated print
agent labels the ticket **FRESH PREPARATION - REMAKE**. The customer
gets a return notification and a new dispatch notification when a replacement takes custody.
Delivery Operations records each verified return in its audit.

During a dispatch pilot rollback, a branch manager can resume an existing checkout pause and
reconcile already booked or collected partner orders from Delivery Exceptions.
The partner pickup guard stays in place until branch staff reconcile the booking.
