# Delivery experience release gate

Keep the feature flags and existing pickup experience intact. Run this matrix on a
staging build with an authorized test branch, test customers and a test rider;
do not use a real payment or live customer address. Record build SHA, device,
OS/browser version, result, and screenshot or screen recording for each scenario.

## Customer (Android Chrome/PWA and iPhone Safari/PWA)

- At 320, 390 and 430 CSS px: Home, menu, address picker, cart, checkout,
  orders, profile. No clipped labels, horizontal page scrolling, overlapping
  fixed controls or obscured keyboard inputs. At large text sizes, all actions
  remain reachable. Check keyboard/screen-reader focus and pressed, selected,
  loading, disabled, error and success contrast.
- Open and close dish details at least 50 times with normal motion, alternating
  dishes, Back, close and dismissal gestures. Record uncaught browser errors and
  confirm cart, scrolling and tap targets remain functional.
- Switch Pickup/Delivery on Home, Menu and cart; preserve cart, display only
  the relevant destination and mode, and recheck a change of branch.
- Allow precise GPS outdoors, try approximate GPS indoors, deny permission,
  cancel map, reopen and move pin; GPS or geocoder callbacks must never replace
  a manually confirmed point. Confirm the map expressly. Record actual accuracy
  and compare the stored point on the rider map; do not infer accuracy from a
  mocked browser.
- Reuse a saved address with a pin; verify an address without a pin requires
  confirmation. Change accounts while map/quote is loading; old address and
  price must not appear. Check logout across tabs and expired sessions.
- Check covered, outside-area, fully booked, paused and closed zones. Select
  today/tomorrow/future dates, change cart after quoting, verify price and slot
  recheck, use pickup fallback without losing the cart.
- In payment sandbox test cancellation, failure, network drop, repeated taps,
  reload and recovery. Verify exactly one paid order, the same pinned address
  and consistent item totals/fees/taxes.
- Enable notifications by explicit action, decline and later enable via
  preferences, background/close the installed PWA and receive a test status
  notification. Tap it to open the correct order. Confirm opt-out and account
  switching. Check Android and iOS separately, including browser restrictions.

## Operations and rider

- Set explicit branch business hours before opening delivery. Missing hours must
  block new promises and recurring generation, but must not block pausing an
  existing window or recovering existing orders.
- Configure coverage once, publish verified coverage intentionally, configure
  recurring operating days/hours and active approved riders. Let the scheduler
  run across business midnight (IST); verify future windows are created without
  overwriting manual pauses, overrides, orders or assigning the same rider to
  overlapping windows. Confirm disabled feature flags never activate delivery.
- Switch branch while dispatch refresh is delayed. No prior-branch rows or rider
  names should appear. Check empty, loading, error and active order boards.
- Enroll rider once, approve device, sign in, deny/allow location, revoke or
  replace phone with confirmation, resume after backgrounding, and verify
  branch access and existing trip data remain correctly scoped.
- On real Android and iOS rider devices, accept a test trip, collect at branch,
  navigate to the confirmed order coordinates (not the rider location or a new
  geocode), verify address and contact, complete using test delivery code,
  and verify customer order status. Test network loss and recovery.
- Verify staff push and kitchen alarm independently, including after device
  restart; an enabled kitchen alarm preference is not proof of audible alerts.
- Record daylight/low-light readability and tap feedback, along with a
  mobile screenshot review. Do not mark visual or real-device verification
  passed solely on automated browser results.

Release requires green CI, no critical regressions, and recorded device results
reviewed by the owner. The checklist records required tests, not completed tests.
