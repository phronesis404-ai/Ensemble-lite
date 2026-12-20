# Ensemble source export

Portable source snapshot of `phronesis404-ai/revera-mod`, branch `arena/68f69b03-revera-mod`, commit `91408e4c8e515da16df3e4feed1a2f1546140c67`. This is a copy of the tracked source checkout, not a recreation. The upstream README is preserved as [`README.upstream.md`](README.upstream.md); verify its branding and release claims against current build files before reusing.

## Build

Requirements: JDK 17, Android SDK with compileSdk 37 platform/build tools. Rebuilding native Android transport additionally uses the Android NDK (the script defaults to `28.0.13004108`) and Rust Android targets `aarch64-linux-android` and `armv7-linux-androideabi`.

From `base/` (Windows: `gradlew.bat`):

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

The checked-in ARM native libraries are under `engine-android/src/main/jniLibs/`. Some live/integration tests need external services or a signed-in browser. CI verified tests and the debug APK for this branch.

## Secrets and services

`.env.example` is illustrative only; Gradle does not automatically load it. Do not commit real credentials or keystores. GitHub release signing expects `ENSEMBLE21_DEBUG_KEYSTORE_BASE64`, `ENSEMBLE21_RELEASE_KEYSTORE_BASE64`, `ENSEMBLE21_RELEASE_KEYSTORE_PASSWORD`, `ENSEMBLE21_RELEASE_KEY_ALIAS`, `ENSEMBLE21_RELEASE_KEY_PASSWORD`, and `ENSEMBLE21_SIGNING_LINEAGE_BASE64`. No secret values or signing files are included. The app uses external services, including Spotify, YouTube Music/Google, lyric providers, Genius, Radio Browser, translation and GitHub; availability and account/API requirements are not bundled or guaranteed.

## Included / excluded

Includes tracked source, tests, fixtures, assets, Gradle configuration/wrapper, Rust crates, checked-in native libraries, NewPipe extractor source, docs, tools, licenses/notices and GitHub workflows. Excludes the older tracked `Revera-v1.0.10.zip`, `.git` history, local untracked analysis, generated builds/caches, and credentials.

Verified application IDs are `app.ensemble.dev` and `app.ensemble.automixlab`. Some older documentation/workflow history contains inconsistent naming; verify `base/app/build.gradle.kts` and `.github/workflows/android.yml`.
