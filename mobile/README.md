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

Pull requests build and lint both apps and verify the signing script with a temporary key. For repeatable installs and updates, run **Verify Android apps** on the `dev` branch. The distribution job publishes the signed `gokul-dev-android` artifact when the DEV secrets are configured. A manual run on `dev` fails with setup instructions if the secrets are missing. Automatic builds can pass without publishing while both secrets are unset.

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

GET-17 adds staff login, GET-28 adds rider identity, and GET-40 handles production signing and private distribution. The DEV scaffold only makes a public, read-only request.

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

Keep the original DEV signing key from the existing signing workflow. Increment `versionCode` in `mobile/app-config.gradle` before publishing a different release. The CI signing job produces two verified signed APKs. To additionally publish them to the installation centre, configure the protected **android-dev-signing** environment:

- Secrets: `MOBILE_RELEASE_ACCESS_KEY_ID`, `MOBILE_RELEASE_SECRET_ACCESS_KEY`. Use a dedicated release bucket with access scoped to this publication prefix; never reuse a customer/media/production key.
- Variables: `MOBILE_RELEASE_BUCKET`, `MOBILE_RELEASE_ENDPOINT` (HTTPS S3-compatible endpoint), `MOBILE_RELEASE_PUBLIC_BASE_URL` (HTTPS public read-only origin; no trailing slash required).
- Frontend runtime environment: `GOKUL_ANDROID_RELEASE_MANIFEST_URL` = `<public base>/mobile/dev/latest.json`.
- The publisher verifies package IDs and signatures, rejects older or same-number different commits, uploads immutable APK paths with SHA-256 and size, then publishes latest.json only after both uploads succeed. A rerun of the already published version is a no-op.
- Without these release hosting variables, the signed CI artifact remains available but the installation page explicitly shows that no release is published. The site never displays a debug APK or unsigned iOS simulator package as an installable build.

### iOS — TestFlight

Create two App Store Connect app records matching the DEV bundle identifiers, configure Apple signing and Push Notifications, archive/upload each build and invite testers. Set frontend server environment variables `GOKUL_STAFF_TESTFLIGHT_URL` and `GOKUL_RIDER_TESTFLIGHT_URL` to their respective TestFlight invitation URLs. Links remain stable across uploaded releases; TestFlight handles updates. Do not attempt a direct unsigned IPA install. The public centre validates links and does not display an installation button before configuration.

Set `GOKUL_MOBILE_RECOMMENDED_BUILD` in the backend only after the matching signed releases are actually available. Do not interrupt an active order, payment or rider shift with a forced update. Android upgrades preserve the device credential when signed by the same key; TestFlight upgrades preserve the app's data under the same bundle/signing identity. Rehearse upgrades on physical devices, including push and location permissions.

### On-duty location and delivery handover

Android now starts a location-typed foreground service from the visible app after an active shift is confirmed; iOS uses Core Location background mode with its visible indicator. Neither collects off duty. Pausing, ending the shift, signing out, revocation or a rejected location request stops sharing. A killed process, revoked permission, stale GPS or loss of network cannot be made available by a UI-only heartbeat. Actual lock-screen and navigation coverage must be rehearsed on signed Android and iPhone devices. The four-digit customer delivery code confirms grouped deliveries; supervisors can explicitly confirm an exception in the web desk, with a recorded actor. Customers without a verified order-owner session must contact their branch for the supervised exception.
