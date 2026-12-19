# Spotifу · Ensemble Lite Nightly

Android music-player source imported from the Google Drive source export and set up as the Ensemble Lite Nightly edition.

## Changes in this branch

- The app label and in-app brand are **Spotifу** (the final `у` matches the requested spelling), and the supplied image is used for the launcher variants, splash screen, welcome screen, and in-app app mark.
- Immersive is no longer a selectable presentation: onboarding and Settings no longer offer it, old saved preferences are forced to Classic, and navigation always uses the standard layout.
- Nightly APK versioning, release asset names, update lookup, and a scheduled/manual GitHub prerelease workflow use `1.2.4-nightly.<run>`.

## Source provenance

The `Ensemble lite` Drive folder contained `Ensemble-1.2.4.zip`, but that archive was truncated before the source tree. The full tracked Android source was available as `Ensemble-source-91408e4c.zip` in the adjacent `Ensemble` Drive folder. The Android project lives in `base/`.

## Build

Requirements: JDK 21, Android SDK platform 37/build tools 36.0.0. From `base/`:

```sh
./gradlew :app:assembleDebug -PappVersionName=1.2.4-nightly.local
./gradlew :app:testDebugUnitTest
```

The nightly workflow publishes ABI-split debug APKs when run manually or on its daily schedule. Those builds use GitHub Actions' temporary debug signing key, so they are installable but successive nightly APKs are not signature-compatible for in-place updates. A persistent signing key must be configured as a GitHub secret to enable upgrade installs.
