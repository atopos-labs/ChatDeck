# Releasing ChatDeck

## Preview APK

Run the checks and build a separately installable preview with Android Studio’s debug signing configuration.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assemblePreview
```

The APK at `app/build/outputs/apk/preview/app-preview.apk` uses package `com.relaychat.preview`. It installs alongside ChatDeck and stores its data separately. Updating any installed APK requires the same package name and signing certificate.

## Distribution builds

The Android application ID for a public release is `com.relaychat`. Use an owner-controlled signing key and keep it available for future updates. For direct APK distribution, use the app signing key. For a Play App Signing upload, use the configured upload key. If distributing through both channels, decide how the public APK will use the same app signing certificate before publishing. The preview certificate is for test builds.

Supply all four variables through your secret manager or a private terminal session. `CHATDECK_KEYSTORE` should be the absolute path to the keystore. Set `CHATDECK_STORE_PASSWORD`, `CHATDECK_KEY_ALIAS`, and `CHATDECK_KEY_PASSWORD` to match it. Keep the signing key and passwords out of Git and release assets.

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:bundleRelease
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
jarsigner -verify app/build/outputs/bundle/release/app-release.aab
```

With no signing variables, Gradle produces unsigned release artifacts. Run a clean install and an update from the previous distribution build before publishing. Check app startup, provider setup, a chat reply, an attachment, and backup export/restore. Confirm that the version code increases and the APK certificate matches the expected signing certificate. For a Play submission, prepare the store listing, privacy policy URL, and applicable Play Console declarations for your account.
