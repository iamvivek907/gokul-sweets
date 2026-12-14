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

The SwiftUI DEV apps in `mobile/ios/` have separate DEV bundle IDs and require iOS 16 or later. Staff and Rider now use their versioned backend workspaces and device approvals; see [Sprint 3 setup and notification configuration](../docs/sprint-3-native-staff.md). Continuous background rider location is future feature work.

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
