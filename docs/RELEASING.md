# MovieHouse releases

MovieHouse checks for updates using the GitHub Releases API for this repository:

`https://api.github.com/repos/maxido254/moviehouse-android/releases/latest`

A release must include a signed APK asset named `MovieHouse.apk`. The APK must be signed with the same private signing key for every release so Android can install updates over the previous MovieHouse installation.

## One-time GitHub setup

1. Create a dedicated Android release keystore and keep a secure offline backup. Do not commit the keystore or passwords.
2. Convert the keystore to Base64 on Windows PowerShell:

   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("moviehouse-release.jks")) | Set-Clipboard
   ```

3. In the GitHub repository, open **Settings → Secrets and variables → Actions**.
4. Add these repository secrets:
   - `MOVIEHOUSE_KEYSTORE_BASE64`: the Base64 output from PowerShell.
   - `MOVIEHOUSE_KEYSTORE_PASSWORD`: keystore password.
   - `MOVIEHOUSE_KEY_ALIAS`: key alias.
   - `MOVIEHOUSE_KEY_PASSWORD`: key password.
5. Under **Variables**, add `MOVIEHOUSE_RELEASE_SIGNING_ENABLED` with value `true`.

The workflow then builds a signed release APK and publishes it to a versioned GitHub Release as `MovieHouse.apk`. The normal debug APK remains available as a workflow artifact for testing and is not used by the in-app updater.

## Publishing a new version

For every release:
1. Increase `versionCode` and update `versionName` in `app/build.gradle.kts`.
2. Push the change to `moviehouse-branding`.
3. The workflow publishes a release tagged `v<versionName>`. Its release notes include the version code, which the app uses when checking whether the release is newer.

Never replace or lose the signing keystore. A different signing key prevents Android from updating an existing installation.

## First signed installation

The app keeps its existing Android application ID to preserve package identity and installed-app compatibility. If the app already installed on a device was signed with a different certificate, Android will reject an in-place update. Back up anything important before uninstalling the older installation and installing the first MovieHouse-signed build.

## Before signing is set up

While `MOVIEHOUSE_RELEASE_SIGNING_ENABLED` is not `true`, the workflow publishes a debug-signed `MovieHouse-debug.apk` for each new version. The in-app updater ignores it.
