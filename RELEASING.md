# Releasing

GitHub Actions builds and signs a release. You approve the signing and publish the draft.

## Set up once

1. Under **Settings > Environments**, create an environment named `release`.
   - Turn on **Required reviewers** and add yourself. Leave **Prevent self-review** off.
   - Under **Deployment branches and tags**, choose **Selected branches and tags**. Add the branch `master` and the tag `v*`.
2. Add these **environment secrets** there, not repository secrets:

   | Name | Value |
   | :--- | :--- |
   | `RELEASE_KEYSTORE_BASE64` | The keystore file as Base64 text |
   | `RELEASE_KEYSTORE_PASSWORD` | Password of the keystore |
   | `RELEASE_KEY_ALIAS` | Name of the key in it |
   | `RELEASE_KEY_PASSWORD` | Password of the key. Leave it out if it is the same |

   PowerShell puts the Base64 text on the clipboard. The file needs no extension:

   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\path\to\keystore")) | Set-Clipboard
   ```

3. Under **Actions > Release**, choose **Run workflow** on `master` and approve it. This tries the build and the key and publishes nothing.

Keep your own backup of the keystore and its passwords. GitHub never shows a secret again, and without the key no update can be installed over an earlier release.

## Each release

1. Raise `versionCode` and `appVersionName` in `app/build.gradle.kts`, and add `fastlane/metadata/android/*/changelogs/<versionCode>.txt`.
2. When that is on `master`, push a tag with the same version:

   ```bash
   git tag v2.3.1
   git push origin v2.3.1
   ```

3. Approve the waiting run under **Actions**. It stops if the key is not the one of the earlier releases.
4. Try an APK from the draft under **Releases** on a phone, then publish the draft.
5. Upload the bundle from the run's `google-play-bundle` artifact to the Play Console.

Do not move a published tag. F-Droid builds that commit again and compares the result with the published APK.
