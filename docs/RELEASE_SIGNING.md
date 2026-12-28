# Release signing

Release APKs must be signed with the project release key, never with the Android debug key.

## Local builds

Expected files (ignored by `base/.gitignore`, never commit them):

- `base/keystore/release.keystore`: the release keystore (PKCS12).
- `base/keystore/keystore.properties`:
  ```
  storeFile=release.keystore
  storePassword=<password>
  keyAlias=ensemble-release
  keyPassword=<password>
  ```

Keep a secure backup of both files. If the key is lost, installed builds cannot update to new ones.

Build and check:

```bash
cd base
./gradlew :app:assembleRelease
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs \
  app/build/outputs/apk/release/app-universal-release.apk
```

The signer must be `CN=Ensemble C0` (release key), with APK Signature Scheme v3.

If no release key is found, the build prints a warning and falls back to the debug key for
non-stable builds. Stable releases (versions without `-beta`/`-nightly`) stop with an error.

## GitHub Actions

`release.yml` reads these repository secrets:

- `ENSEMBLE_KEYSTORE_BASE64`: base64 of `release.keystore`
- `ENSEMBLE_KEYSTORE_PASSWORD`
- `ENSEMBLE_KEY_ALIAS` (`ensemble-release`)
- `ENSEMBLE_KEY_PASSWORD`

`nightly.yml` reads:

- `KEYSTORE_BASE64`: base64 of `release.keystore`
- `KEYSTORE_PASSWORD`

Encode the keystore for a secret without printing it:

```bash
base64 -w0 base/keystore/release.keystore
```
