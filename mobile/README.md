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

Android Studio can open `mobile/` and run either `devDebug` variant. CI uploads each debug APK. Install both on one test device and use **Check connection** in each app. Test with and without connectivity and confirm each icon opens its own app. GET-17 adds staff login, GET-28 adds rider identity, and GET-40 handles production signing and distribution. The DEV scaffold only makes a public, read-only request and asks for no notification or location permissions. Validate iOS needs against the actual roster before committing to scope.
