# Registered staff and rider sign-in

This release adds separate workforce SMS login to the existing native apps. It is
disabled by default. The existing approved-device flow remains available and
customer authentication is unchanged.

## DEV rollout

1. Create a separate MSG91 OTP widget for workforce mobile sign-in supporting
   the server sendOtp and verifyOtp API. MSG91 does not support CAPTCHA or
   invisible verification in its server-side Widget API. Turn both OFF on the
   separate workforce widget only; use SMS, the approved template, and
   provider rate limits. Do not disable CAPTCHA or other abuse
   controls on the existing public customer widget. Verify the workforce
   widget's SMS template, send limits, resend cooldown and expiry.
2. Set `GOKUL_WORKFORCE_OTP_WIDGET_ID` to the real workforce widget identifier
   (not a sample value). Keep `GOKUL_MSG91_SERVER_AUTHKEY` server-only. Configure
   environment isolation, `GOKUL_IDENTITY_RATE_LIMIT_KEY`,
   `GOKUL_IDENTITY_TRUSTED_PROXY_CIDRS` and confirm verified provider abuse
   controls. Confirm the existing staff and rider device feature flags.
3. Deploy the migration and new backend, web admin, Android and iOS apps.
   Enable `GOKUL_WORKFORCE_OTP_ENABLED=true` only in DEV for acceptance.
4. As an owner, open the staff roster or delivery rider roster, choose the
   branch, enter the authorized mobile number and save. Staff OTP cannot issue
   an owner/admin web session. Each workforce account has one registered
   branch. Changing or removing the registration revokes its earlier OTP lease.
5. On a device, select mobile sign-in, enter the registered number and enter
   the SMS code. Test rejection of unregistered numbers, invalid and repeated
   codes, different roles, device replacement and removed registrations.

Disable the new feature for new login attempts if the provider is degraded,
and use approved-device login instead. To revoke existing OTP credentials,
remove the registration in admin. For rider phones, the existing Revoke phone
action also removes the OTP registration. Do not switch on production until
actual DEV SMS delivery and native acceptance testing passes.


## Reverse-proxy acceptance and staggered app updates

Render terminates TLS before forwarding to the backend. Set the trusted proxy
CIDRs only after confirming the actual directly connected ingress addresses and
header overwrite behavior with the hosting operator. Do not trust all addresses
or invent a private network range. Test an HTTPS OTP request from a real phone
and reject an untrusted plaintext request with spoofed forwarding headers. The
integration tests simulate an explicitly trusted TLS-terminating proxy and an
untrusted caller; they are not evidence of the deployed ingress configuration.

Both updated apps prefer staff-issued pickup codes. During staggered updates,
the rider can show a rider-issued code to an older staff app; updated staff
can enter a code shown by an older rider. A legacy rider request can rotate an
existing staff-issued code into a rider-issued code once, preserving its expiry
and failed-attempt count. It cannot disclose the staff-issued proof, or confirm
custody without branch staff checking every package label. Staff cannot switch
back until expiry; use the rider-code fallback instead. Updated screens hide
expired proof and show its remaining validity.

## Owner portal setup

- Staff: Admin → Staff → select an active staff account → Mobile number sign-in.
  Choose an assigned branch if needed and save the registered number.
- Rider: Admin → Delivery dispatch → Delivery setup → Riders → select the
  rider → Mobile number sign-in. Device approval remains an alternative; it
  is not an extra requirement for OTP sign-in.
- Delivery fees: Delivery setup → Coverage & schedule → Set delivery fees.
  Set each published tier's fee and minimum order. Review and approve the
  published-tier pricing policy as owner to charge the entered fixed fees.
  During approval, the owner can enter the final fixed amounts; the policy and
  amounts are saved together, without an intermediate checkout price.
  Strict cost mode instead calculates a fee subject to its cost policy and
  uses the entered tier fee as a floor. Existing paid orders are unchanged.
- Delivery menu: Delivery setup → Coverage & schedule → Set delivery menu
  & hours → select the zone → Select all eligible products → Save zone.
  The selection includes all currently eligible branch products, even when
  a search is active. Adding a new dish later requires updating the zone.
  Up to 5,000 dishes may be saved together; customer availability, hours,
  stock, travel limits and other checkout rules remain enforced.

## Troubleshoot SMS delivery

If registered staff and riders cannot receive SMS, inspect the workforce widget
(not the customer widget) in MSG91. Confirm CAPTCHA and invisible verification
are off, SMS is enabled, the template is approved and the server auth key is
authorized. Set the separate widget ID on the DEV backend, redeploy and try a
registered number. Inspect the redacted provider failure category in the backend
logs; never copy OTPs, auth keys or raw provider responses into logs or tickets.
