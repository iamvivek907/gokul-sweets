# Gokul Android DEV apps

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
