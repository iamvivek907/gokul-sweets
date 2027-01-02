# Gokul mobile DEV apps

`app-staff` and `app-rider` are separately installable Android apps. `core` owns the shared read-only DEV connectivity screen. The apps have separate package IDs and use `https://api-dev.gokulsweets.in`. The existing customer PWA, staff web and Java backend build independently.

| App | DEV package ID |
| --- | --- |
| Gokul Staff | `in.gokulsweets.staff.dev` |
| Gokul Rider | `in.gokulsweets.rider.dev` |

Use JDK 17+, Android SDK Platform 36 and Android Build Tools 35.0.0. Set `ANDROID_HOME` or use an Android Studio local SDK. From `mobile/`:

```sh
./gradlew :app-staff:assembleDevDebug :app-rider:assembleDevDebug :app-staff:lintDevDebug :app-rider:lintDevDebug
```

Android Studio can open `mobile/` and run either `devDebug` variant for local testing. Open each app, tap **Check connection** online and offline, and check the launch screen in landscape on a device or emulator with a display cutout.

## Signed DEV APKs from GitHub Actions

Pull requests build and lint both apps and verify the signing script with a temporary key. For repeatable installs and updates, run **Verify Android apps** on the `dev` branch. The distribution job publishes both signed APKs as a versioned GitHub prerelease and also retains the signed `gokul-dev-android` CI artifact when the DEV secrets are configured. Any distribution run on `dev` reports an explicit failure if the signing secrets are missing; PR builds still verify with a temporary key without publishing.

1. In **Settings → Environments**, create `android-dev-signing`. Limit deployment branches to the `dev` branch.
2. Generate a dedicated DEV key once and keep a secure backup of the keystore and its password. Use the same password for the PKCS12 store and key. Treat this key separately from future production signing.
3. Add `ANDROID_DEV_KEYSTORE_BASE64` and `ANDROID_DEV_KEYSTORE_PASSWORD` as secrets in that environment. With GitHub CLI signed in to the repository, run the following commands and enter the keystore password when prompted.

```sh
keytool -genkeypair -keystore "$HOME/gokul-dev-android.p12" -storetype PKCS12 \
  -alias gokul-dev -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Gokul Android DEV'
base64 < "$HOME/gokul-dev-android.p12" | tr -d '\n' | gh secret set ANDROID_DEV_KEYSTORE_BASE64 --env android-dev-signing
gh secret set ANDROID_DEV_KEYSTORE_PASSWORD --env android-dev-signing
```

Download `gokul-dev-android` and install the two APKs. Confirm an upgrade by downloading a later signed artifact and running `adb install -r` for each app without uninstalling it. Android may require a one-time uninstall of any earlier debug-signed DEV APK that used the same package ID. Uninstall clears local app data.

GET-40 handles production signing and distribution; DEV apps use only the DEV backend and cannot be treated as production apps.

## Gokul Staff and Rider on iPhone

The SwiftUI DEV apps in `mobile/ios/` have separate DEV bundle IDs and require iOS 16 or later. Staff and Rider now use their versioned backend workspaces and device approvals; see [Sprint 3 setup and notification configuration](../docs/sprint-3-native-staff.md). Background rider location is gated by an active shift and requires signed-device validation.

1. On a Mac with Xcode, run `brew install xcodegen`, then `cd mobile/ios && xcodegen generate && open GokulDev.xcodeproj`.
2. Select **GokulStaff** or **GokulRider** and an iPhone simulator. Press **Run**. Verify both apps display distinct names and can coexist.
3. To test on a physical iPhone, add your Apple Account in Xcode, select a Signing Team in **Signing & Capabilities**, connect your iPhone, turn on Developer Mode if prompted, select the phone, and press **Run** for each scheme. If the DEV bundle IDs are already registered to a different team, use your own unique suffix for local device testing.
4. In each app, tap **Check connection**. Test once on Wi-Fi or cellular and again in Airplane Mode with Wi-Fi off. Then reconnect and retry. Also check portrait, landscape, larger text, and VoiceOver.
5. For installation without a Mac connection, sign and upload each build to its own App Store Connect app record using your Apple Developer Program team, then invite testers through TestFlight. The two targets include distinct AppIcon assets. GitHub's **Verify iOS apps** workflow checks their unsigned simulator builds and packaged icons. Before inviting testers, archive each scheme using the device destination and validate it in Xcode Organizer with your Apple team.

See [Apple's guide to running on a simulator or device](https://developer.apple.com/documentation/xcode/running-your-app-on-simulated-or-physical-devices) and [TestFlight](https://developer.apple.com/testflight/).

### Rider delivery offers (build 3)

The rider app has its own FCM application identifiers and APNs topic. Configure the
`GOKUL_RIDER_FCM_APP_ID`, `GOKUL_RIDER_FCM_API_KEY`, `GOKUL_RIDER_FCM_PROJECT_ID`, and
`GOKUL_RIDER_FCM_SENDER_ID` build variables for the registered Rider DEV application.
The iOS Rider target has the APNs entitlement; a signed provisioning profile with
Push Notifications enabled is required. Use the Rider **Enable delivery alerts**
action and verify a real offer arrives while locked, with sound, appropriate expiry
and correct navigation. With notifications disabled/unconfigured the app retains
foreground polling; matching still requires a recent GPS fix and active shift.

## Installation and update centre (build 4)

The dedicated DEV page is **https://dev.gokulsweets.in/downloads/apps** after the frontend is deployed. Staff and Rider have an in-app **App installation & updates** action; the staff-notifications admin screen links to the same page. It is not a credential-sharing page: device approval remains mandatory.

### Android — signed release publication

The signing job checks the deployed DEV compatibility endpoint and requires both approved sign-in
flows. With `GOKUL_DEPLOYMENT_ENVIRONMENT=DEV`, both device flags default to enabled when omitted.
`GOKUL_FEATURES_SECURE_STAFF_SESSIONS` also defaults to enabled and is required for Staff sign-in.
An explicit `false` override still disables the relevant flow. If publishing stops at the compatibility
check, deploy the DEV backend, verify that both login fields are true, then rerun **Verify Android apps**.

The public GitHub repository is the default APK host. No extra bucket, web-server token or frontend redeployment is needed for each update. Configure the protected **android-dev-signing** environment with the two persistent signing secrets above, merge the reviewed change to DEV, and run **Verify Android apps** on DEV. The first successfully signed publication appears on the DEV installation centre within its five-minute refresh interval.

- Each workflow run allocates a monotonic Android versionCode; reruns use the same code. Both APKs must have the same signing certificate, package IDs and version. The publisher compares certificate fingerprints and version history against retained release metadata and refuses downgraded or conflicting versions. Withdrawing an older APK asset does not block a higher correctly signed build; retain the historical release metadata for signing-key continuity. A retry of an incomplete or withdrawn same-build release fails closed rather than overwriting its assets.
- The workflow first stages a draft prerelease, verifies both uploaded assets against the signed APK SHA-256 and size, then publishes. It never marks a DEV release as the repository's latest production release.
- The website discovers the highest complete published release and validates the two canonical download URLs and matched asset digests. A draft or incomplete release cannot replace a working download. Transient upstream failures (timeouts, rate limits, invalid responses) retain the last verified
  catalogue snapshot; a successful withdrawal clears availability. The data cache is isolated
  by source URL, and an unconfigured or cold catalogue fails closed. Android apps check the same public catalogue for update availability without transmitting device credentials.
- If an optional existing release-storage mirror is required, configure the dedicated bucket and keys `MOBILE_RELEASE_ACCESS_KEY_ID`, `MOBILE_RELEASE_SECRET_ACCESS_KEY`, `MOBILE_RELEASE_BUCKET`, `MOBILE_RELEASE_ENDPOINT`, `MOBILE_RELEASE_PUBLIC_BASE_URL`. The website defaults to GitHub; the optional environment variable `GOKUL_ANDROID_RELEASE_MANIFEST_URL` selects the dedicated mirror instead.
- Production website must not serve test APKs; it links to the separate DEV centre. Production Android package/signing and backend separation remain GET-40. Retain secure backups of the permanent signing key: do not create a new key for a routine release or use the temporary CI rehearsal key.

### iOS — App Store and TestFlight

For production publish the two iOS production bundle IDs in App Store Connect (an unlisted App Store app is suitable for an internal team). Set frontend server variables `GOKUL_STAFF_APP_STORE_URL` and `GOKUL_RIDER_APP_STORE_URL` to their canonical HTTPS App Store listing links, then deploy the frontend. Production users will use Apple's normal App Store installation and updates. DEV continues to use `GOKUL_STAFF_TESTFLIGHT_URL` and `GOKUL_RIDER_TESTFLIGHT_URL` for optional beta testing. No direct unsigned IPA download is advertised.

Set backend `GOKUL_MOBILE_RECOMMENDED_BUILD` only for the iOS compatibility hint after the matching iOS release is available: Android now discovers its own published version from the website. Never interrupt active work with a forced update. Rehearse upgrades on physical devices, including push and location permissions.

### On-duty location and delivery handover

Android now starts a location-typed foreground service from the visible app after an active shift is confirmed; iOS uses Core Location background mode with its visible indicator. Neither collects off duty. Pausing, ending the shift, signing out, revocation or a rejected location request stops sharing. A killed process, revoked permission, stale GPS or loss of network cannot be made available by a UI-only heartbeat. Actual lock-screen and navigation coverage must be rehearsed on signed Android and iPhone devices. The four-digit customer delivery code confirms grouped deliveries; supervisors can explicitly confirm an exception in the web desk, with a recorded actor. Customers without a verified order-owner session must contact their branch for the supervised exception.

### Protected pilot distribution

The owner administrator is accountable for release approval. The branch pilot
lead verifies device installation, in-place upgrade and push registration for
Staff and Rider before widening distribution.

- Android DEV uses the existing Staff and Rider signing key and app IDs.
  Run **Verify Android apps** on `dev` with **private_pilot** enabled to obtain
  an encrypted signed pilot archive. The private run skips catalogue publication.
  The existing public DEV catalogue still serves the normal DEV release workflow.
- iOS DEV uses `in.gokulsweets.staff.dev` and `in.gokulsweets.rider.dev`. Run
  **Verify iOS apps** on `dev` with **private_pilot** enabled after setting up
  `ios-dev-signing` with the DEV team variable, an Apple Distribution
  certificate and its password, and individual Ad Hoc profiles containing the
  authorized devices. Distribution-signed DEV apps use the APNs production
  transport with DEV bundle IDs and the DEV backend. Simulator workflows
  require none of these secrets.
- Both pilot workflows require the `MOBILE_PILOT_PASSPHRASE` environment secret.
  Exchange the passphrase only through an approved private channel. Download the
  encrypted artifact, decrypt with `gpg --decrypt`, and extract the resulting
  tar archive. Keep raw packages and signing materials off public storage.
- Production build configurations have distinct IDs, API origins and push
  settings. Android production variables start with `PRODUCTION_` and never
  read the DEV Firebase values. iOS Production uses the production bundle IDs
  and APNs environment. Production signing and distribution require protected
  production credentials and explicit release approval.

The DEV signing environments should allow only the DEV branch. Configure
required reviewers where supported and leave production credentials out of DEV.
Physical-device installation and upgrade remain release acceptance checks.

### Staff and Rider sign-in

Approve the phone in **Order Desk → Staff app devices** or **Delivery Dispatch → Rider devices
and shifts**. The approval displays a username and device password. Share both directly with
the person using the phone. The Staff username comes from the staff web account. Rider usernames
come from the branch roster. Staff use the issued device password on the phone and their usual
web password in the Admin portal.

The first successful sign-in binds that approval to the app installation. If the response is lost,
retry with the same details on the same phone. Signing out online revokes the approval.
A replacement phone needs a fresh approval. Staff can search by order number or page through
the queue in response-deadline order, even while another device handles orders.


### Acceptance alerts

Staff acceptance reminders are sent to the current eligible recipient while the order
is pending, approximately every 25 seconds following successful provider submission.
Rider offers receive a reminder approximately every 12 seconds while still live.
The outbox rechecks scope, account/device status, order or offer state and its deadline
before each send. The operating system delivers native notification sounds with the app
backgrounded; the app does not bypass notification permissions, silent mode or Focus.
Android retains a previously muted/disabled rider channel. iOS uses the bundled
short escalation sound. Existing staff and rider push credentials/feature prerequisites
are unchanged. A provider submission is not proof of device delivery; an in-flight
alert may arrive after a decision, but no subsequent reminder should be scheduled.
Verify both apps on physical devices: foreground, background, locked device,
notification permission denial, muted channel, acceptance/rejection on another device,
offer expiry and sign-out. Closed/force-stopped apps and OS delivery throttling are
not guaranteed to ring, and no indefinite alarm is attempted.
