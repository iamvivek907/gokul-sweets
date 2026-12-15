# Sprint 3 staff, rider and checkout operations

This runbook accompanies GET-17, GET-18, GET-19, GET-22, GET-26 and GET-28. Use DEV and test payments before enabling a branch for live ordering.

## Counter setup and ownership

| Role | Before opening | During an incident |
| --- | --- | --- |
| Duty lead | Select the correct branch in Order desk, approve their Staff phone, verify both alert sounds and check the station queue | Accept or decline before the displayed deadline, record a reason for a decline, and inform the backup if availability changes |
| Backup | Confirm their own staff account, device, sound permission and branch access | Watch the queue and respond when the primary is unavailable |
| Manager | Confirm the roster, station audio, internet, printer and alert health. Review pause controls | Own escalation, customer contact, refunds and reconciliation. Resume checkout only after service is restored |
| Dispatch supervisor | Check rider devices, zones, available windows, shift presence and outstanding jobs | Resolve an assigned trip before replacing a rider or approving another device |

Use the Order desk acceptance settings to select the duty lead, backup and manager. Each staff account approves its own phone under **Staff app devices**. Enter the credential directly into the Staff app. Keep the credential private. Use one phone per approved device. The current branch is displayed in the app and cannot be changed by the phone. To switch branches, approve a new credential from the authorized branch's order desk. The parent secure browser session must remain active. Native access is bounded by that session and a maximum twelve-hour shift. Revoked, expired and changed-role sessions lose access. Sign out locally and revoke lost phones from the portal.

## Native notifications

- Android uses FCM data notifications, separate new-order and escalation channels, OS sound settings and private generic notification text. The app can show the queue from a notification tap. Enable app notifications and sound on both channels.
- iOS uses APNs, separate categories and bundled sounds. Allow notifications and sound in Settings. The app opens its queue when a notification is tapped. For a TestFlight distribution use the production APNs entitlement and endpoint; use the development entitlement on a development-signed phone.
- The provider receives a generic alert only. The app retrieves the current authorized queue after opening. The server uses the existing branch/permission/target rules and a short-lived durable outbox, with bounded retries. Provider acceptance is different from a staff member actually hearing the alert.
- After sign-in, use **Enable staff alerts**, **Check alert health**, and **Send test alert**. Confirm both ordinary and escalation sounds on the physical phone. A muted phone or a denied OS permission needs manual correction. Server deadlines and the existing web/email escalation continue independently.
- Keep the kitchen station running with its existing order desk alarm and print agent. Test that station locally before every shift. Phone configuration must not replace the kitchen alarm. Check the order desk when either alert path misses an event.

### DEV configuration

Backend: enable secure staff sessions, the existing isolated staff alerts and acceptance features, and `GOKUL_STAFF_DEVICE_SESSIONS_ENABLED=true`. Enable `GOKUL_RIDER_DEVICES_ENABLED=true` when testing rider enrollment. Existing dispatch pilot and economics prerequisites still apply.

For FCM HTTP v1, provide the dedicated DEV project's service account JSON as base64 in `GOKUL_STAFF_NATIVE_PUSH_FCM_ACCOUNT_BASE64`. The Android build receives only public project/app identifiers in `GOKUL_FCM_APP_ID`, `GOKUL_FCM_API_KEY`, `GOKUL_FCM_PROJECT_ID` and `GOKUL_FCM_SENDER_ID`. Keep the provider account private on the backend.

For APNs, configure `GOKUL_STAFF_NATIVE_PUSH_APNS_KEY_BASE64` (base64 of the PKCS8 .p8 file), `GOKUL_STAFF_NATIVE_PUSH_APNS_TEAM`, `GOKUL_STAFF_NATIVE_PUSH_APNS_KEY_ID`, `GOKUL_STAFF_NATIVE_PUSH_APNS_TOPIC` and `GOKUL_STAFF_NATIVE_PUSH_APNS_SANDBOX`. Match the Apple provisioning profile and the DEV bundle identifier. Do not put a private key into an app bundle, repository or client build environment. Provider settings default to empty.

## Paid order workflow

The web order desk and the native queue share the same authoritative acceptance decision. A double tap or repeated decision uses an idempotency key, and the backend applies the same order lock as cancellation. On connection loss, use **Check or retry** or refresh the queue. Check the recorded decision before beginning preparation. If another authorized staff member already decided the order, display the server's outcome. A decline uses the existing cancellation/refund workflow. The manager reviews any escalation or timeout on the web desk, including the branch pause and refunds.

## Incident rehearsal

Complete with the branch manager and duty lead before releasing to real customers. Record date, primary, backup, manager, action and outcome for each scenario.

| Scenario | Immediate action and responsible person | Rehearsal result |
| --- | --- | --- |
| Primary phone lost, off or muted | Backup checks web desk and responds. Manager revokes lost device, issues replacement and runs a test alert | Pending physical rehearsal |
| Counter sound station fails | Duty lead keeps phone and manual queue available. Manager restores and tests station sound before returning to ordinary operation | Pending physical rehearsal |
| Branch internet fails | Duty lead uses independent mobile data where available. Backup checks queue. Manager reviews branch pause and verifies payment/acceptance state on reconnection | Pending physical rehearsal |
| Printer fails | Duty lead follows order-desk preparation tickets manually. Manager restores agent and checks current print job status before reprinting | Pending physical rehearsal |
| Rider misses shift or phone lost | Dispatch supervisor checks active job and stale state, revokes/replaces device, records exception and reassigns following current pilot rules | Pending physical rehearsal |

If no confirmed network path exists, stop promising acceptance and have the manager reconcile order and payment state when access returns. Never create a replacement paid order or print duplicate tickets solely from an uncertain response.

## Rider identity and dispatch

In the dispatch board, add riders through the existing branch roster. Approve the rider phone separately in **Rider devices and shifts**. Enter that credential in Gokul Rider. Approved tokens expire after fourteen days and are replaced when a device is reapproved. The app reports own active assignments and has Start shift, Pause shift, End shift and Sign out controls. Heartbeats while the app runs keep the active shift fresh. After two minutes without presence the rider is stale. The pilot's existing zone-specific availability windows still control assignments, with the roster showing their available zones. Approved riders require active, fresh, non-revoked presence when assigned. Legacy manual riders remain usable until enrolled. Revocation or suspension blocks new assignments. Resolve active jobs in the dispatch desk before replacing a rider. Grouped trip offers and foreground location matching are available through the separate grouped-trip feature flag. See [grouped delivery dispatch](grouped-delivery-dispatch.md). Background continuous location remains a later shipping capability.

## Checkout and client releases

Both fulfillment modes use the checkout navigation and existing server quotes, inventory, fees, availability, payment and idempotency. Compact and desktop pickup share a saved attempt for uncertain create-order responses. Delivery keeps its existing reservation proof and stable retry key. Check or release an unresolved attempt before changing fulfillment. Recover the original payment/order from the server following a redirect, refresh or lost response.

Keep `/api/mobile/v1` compatible with older installed builds. The public compatibility response exposes the API version and recommended build. Set `GOKUL_MOBILE_RECOMMENDED_BUILD` only after distributing the build. In DEV, first verify on Android and iPhone, then use internal distribution and staged rollout. Pause rollout if acceptance, payment or dispatch recovery regresses. Native app updates preserve protected credentials, revalidate on open and fetch current state. The PWA service worker waits for previous controlled windows to close before activating, so a checkout or staff tab can finish its current task. Private routes remain network-only. Sign out and check that a new account cannot view the previous account's queue or assignments.

## Release evidence

| Check | Evidence required |
| --- | --- |
| Staff decisions | Same order on web and two phones, simultaneous decisions, duplicate key, wrong branch, lost response, role change and revocation |
| Notifications | Foreground, background, locked, muted, denied permissions, offline, duplicate delivery, revoked/stale phone, actual escalation and independent kitchen alarm |
| Counter | Rehearse every scenario above with named owners and record outcomes |
| Checkout | Last stock/slot concurrently, expired quote, double Pay, provider redirect, lost response, switch fulfillment while unresolved, retry after refresh |
| Safe update | Old client with new backend, active checkout while worker waits, install update, sign-out isolation |
| Rider | Two riders with different assignments, zone/window restrictions, active/paused/off-duty/stale state, lost phone, suspension, active trip exception |

Real phones, signed provider delivery, actual payment-provider testing and branch rehearsals are release evidence, to be completed in DEV with the shop team.
