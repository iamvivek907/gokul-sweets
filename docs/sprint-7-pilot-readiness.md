# Sprint 7 DEV pilot readiness

| Story | Change and evidence |
| --- | --- |
| GET-27 | Native Staff and Rider workspaces use a shared accessible shell with distinct Gokul palettes, sign-in guidance, Android launcher artwork, and readable order and trip cards. Existing queue pagination, secure device sign-in, pickup confirmation and customer delivery verification remain the source of truth. |
| GET-35 | Delivery Dispatch shows read-only recommendations and a branch rollout control. The scheduler may create offers only after a supervisor records reviewed device and route evidence for that branch. |
| GET-41 | Use the scenario matrix below for the sandbox payment, kitchen and real-phone dress rehearsal. Record evidence for every scenario before opening paid pilot capacity. |
| GET-43 | The backend workflow runs a disposable database restore. Use the handoff and paused-service recovery steps below for DEV. |

## Dispatch rehearsal

1. Keep the branch in Shadow mode. In Delivery Dispatch select **Optimize trips**. Record branch, server time, suggested stops and rider IDs, route confidence, and the dispatcher’s eventual selection. Compare pickup ETA and returned orders with physical observations. Preview does not reserve trips or message riders.
2. Include a declined or expired offer, stale GPS, slow routing, different preparation times, a revised trip, and a rider already delivering. Confirm the next preview recomputes eligibility from live data and an accepted trip stays visible until the rider accepts a revision.
3. Record the build numbers, device receipt and road ETA observations in **Device and route review evidence** before selecting **Approve automatic offers**. The existing deployment-level scheduler setting must also be enabled for automated offers. Approval is per branch.
4. Select **Return to shadow** and record the reason during a simulated outage. Verify no new scheduler offers or revisions, the existing trip remains assigned, and a dispatcher can still offer or assign manually. Check the second branch remains in its own mode.

## Real-device and sandbox matrix

| Scenario | Capture in GET-27 or GET-41 |
| --- | --- |
| Signed Staff and Rider apps | Exact merge SHA, Android or iOS build and OS, in-place install, distinct launcher icons, username/password device approval, sign-out and reconnect, and lock-screen alerts. Use synthetic accounts. |
| Accessibility | TalkBack and VoiceOver, 200% text, English and Hindi, keyboard focus, offline and error messages, and no clipped actions. Capture web at 320, 390, 768 and 1280 CSS px. Review contrast and actual device screenshots. |
| Busy queue | Load at least 100 synthetic orders into one DEV branch. Verify first-page deadline ordering, search for a late-page order, handled filter, pagination, and recovery after a device loses signal while accepting. |
| Payment and kitchen | Test a successful sandbox payment, Staff accept and kitchen ticket, rejection, no-response escalation/refund and staff takeover. Record provider confirmation and printer receipts without customer data. |
| Rider pickup and delivery | Record fresh/stale GPS, offer expiry/decline, wrong package and wrong code rejected, successful branch pickup with every stop checked, offline delivery update, and a customer code that confirms exactly one stop. Verify manual dispatch and supervisor handover during the incident. |

Record each result with timestamp and time zone, branch, operator role, network conditions, expected outcome, observed outcome and follow-up owner. Code and CI checks do not provide provider or physical-phone delivery evidence.

## Restore and handoff

- CI runs [the restore script](../backend/scripts/drill-test-database-restore.sh) against its disposable PostgreSQL container after tests. It creates a separate database, restores a logical archive, checks migration history and operational row counts, and removes the temporary database and archive.
- For a DEV recovery rehearsal use a new isolated restore database, a redacted snapshot and a disposable service. Keep provider sends and automatic offers disabled on the recovered service. Start the backend, confirm migrations and readiness, then reconnect the supported mobile builds and verify sessions, active trips, queue contents and payment recovery against the DEV evidence. Record elapsed time and oldest missing data, if any.
- Rehearse pausing and restoring service on the disposable instance. Confirm the old app can read the compatible backend after restart, a fresh app can sign in, and ambiguous actions recover from the authoritative state. During an incident the branch supervisor handles manual assignment and custody, the DEV release operator owns rollback and schema compatibility, and support owns customer communication.
- Record the tested frontend, backend and APK/TestFlight revisions, effective rollout controls, remaining gaps and incident contacts. Use references and timestamps in diagnostics. Keep passwords, customer contact data, tokens and verification codes out of evidence and screenshots.

### Native handover and rider payouts

In DEV, the native acceptance queue, approved devices, grouped trips and rider payouts default on. Automatic offers still require a branch rollout approval and usable routing. A Rider who switches offline stops receiving new offers and keeps custody of accepted work until normal dispatch eligibility or timing rules require a supervisor to intervene.

On the Staff device, match each package label and enter the Rider pickup code in Pickups. Only branch staff with delivery dispatch permission can complete the handover. The Rider still uses the customer's separate delivery code at drop-off.

In **Delivery dispatch → Rider payouts**, a staff member with payroll management access confirms actual earnings for a completed trip. An estimate never funds a payout. The rider can request cash or use the UPI ID or bank account saved in Profile. The first staff member to start a request records cash after handover or records the transfer reference after confirming settlement in the external bank or UPI app. Before a retry, verify the original transfer and refresh the payout queue.

To test online details in DEV, configure a stable, high-entropy `GOKUL_RIDER_PAYOUT_DETAILS_PASSWORD` on the backend through Render and keep it available across restarts. Verify that UPI and bank details can be saved and that only the payroll user handling the request can open its saved destination. Cash is available without this secret. Use test destinations and references. Never enter real financial account details in CI fixtures.

### Branch delivery setup and payout reconciliation

Open **Delivery dispatch → Set up riders and delivery zones → Zones and windows** to create a zone, choose eligible products, draw and review its boundary on the map, and add an open delivery window. In **Rider onboarding**, create the rider, approve their phone, and assign the window. The rider can then sign in and allow precise location before going online.

Begin a payout in one Admin tab. If the tab or approver is unavailable, a branch supervisor with payroll access can reconcile after ten minutes. Check the original bank, UPI, or cash records and record the payment reference or reason and verification note. The reconciliation screen does not authorize a new transfer. Confirm positive rescue compensation at the amount already recorded during the custody transfer.

### DEV phone alert setup

Android uses the Firebase client configuration in each signed APK and a server-side
FCM sender shared by Staff and Rider. On the DEV Render backend, verify
`GOKUL_FEATURES_STAFF_ORDER_ALERTS=true` and that
`GOKUL_STAFF_NATIVE_PUSH_FCM_ACCOUNT_BASE64` contains the existing DEV Firebase
service-account JSON in base64. The sender needs FCM send access to the Firebase
project used by the APKs, with the Firebase Cloud Messaging API enabled. Use Render's
secret entry and never include the value in a ticket or test log. A server-only
configuration change needs a DEV backend redeploy. Rebuild the APKs if their client
configuration changes.

On Staff, allow notifications and sound, open Profile, enable alerts, check alert
health, and send a test. A queued test is not a receipt. Confirm it arrives with the
screen locked. On Rider, enable alerts in Profile and confirm an actual DEV offer
triggers a locked-screen alert. iOS uses separate DEV APNs configuration and needs
a signed build on an enrolled iPhone to verify delivery.

### Manual coverage and GET-48 rollout

Open **Delivery dispatch → Set up riders and delivery zones → Zones and windows**,
choose **Coverage map** on the saved zone, then select **Open coverage map**. Tap or drag the numbered
points, review the draft against the published outline, then publish. Draft
drawing does not change live coverage. A concurrent publication forces a reload.
The map uses OpenStreetMap tiles and needs no Google key.

This is the manual editor for the existing coverage engine. Before applying a
PostGIS schema migration for GET-48, verify PostGIS is available on the DEV
database and installable by the migration role, use a matching PostGIS service in
CI and in both deployment smoke profiles, and rehearse restoring the spatial
schema to a disposable database. Use measured two-wheeler routes for Tamkuhi Road
and Tamkuhi Raj before starting shadow comparison. Verified rings, shared
corridors, route-ranked checkout and branch switchback remain separate rollout
work. Existing reviewed coverage and reservation rules still apply.
