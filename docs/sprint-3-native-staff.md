# Sprint 3 native staff queue

The first GET-17 slice connects the Android and iOS Staff DEV apps to the existing paid-order acceptance queue. The Rider DEV apps keep their connectivity screen. The native queue is read-only while mobile decisions and enrollment are being implemented.

## Access and rollout

- Issue a short-lived staff device credential for the intended branch using the authenticated staff portal API introduced in [Sprint 2](sprint-2-paid-order-operations.md). Enrollment UI and routine renewal are follow-up work. Enter only the device credential in the native app.
- The Staff apps use the existing DEV API origin. The native route needs secure staff sessions and `GOKUL_STAFF_DEVICE_SESSIONS_ENABLED=true`. Neither setting is changed by this work. Existing acceptance enrollment controls whether new paid orders enter the queue.
- `GET /api/mobile/v1/staff/order-acceptance` requires the staff device credential in the Authorization header and returns `branchId` and `orders`. The branch is taken from the live device session. A browser credential cannot authorize this route.
- Device verification checks expiry, revocation, the parent web session, current role, branch access, and `ORDER_VIEW`. The route returns at most 50 decisions in the same order as the web desk. The response has `Cache-Control: no-store` and omits customer names, phones and addresses.
- Native code keeps the credential in memory and clears the credential and displayed queue when the app goes to the background. If access expires or is revoked, obtain a fresh credential. Use the existing web desk to acknowledge or decline orders.

## Verification

Compare the same DEV branch on the staff web desk and each native client. Use two seeded branches to confirm that the native client can see only its assigned branch. Revoke the device and verify that another queue read is denied. Confirm an empty queue, no network, and a disabled DEV rollout setting each receive an explicit message. With a slow queue response, change or clear the credential and verify the old branch never reappears. Background the app during a load, return, and verify a fresh load can start immediately.

Real device rehearsal, mobile decisions and recovery of uncertain actions are pending. The remaining Sprint 3 scope covers native alert delivery and health (GET-18), the counter runbook and rehearsal (GET-19), checkout and payment recovery (GET-22), client update safety (GET-26), and rider identity and shift management (GET-28).
