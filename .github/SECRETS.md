# Required GitHub Actions secrets

Configure these repository secrets under **Settings -> Secrets and variables -> Actions** for
`AMWolfstein/Sistrum`. No secret values belong in the repository.

## Android signing

Used by **Android Build** and **Android Release**. Both workflows fail during the signing setup step if
any of these values is empty.

| Secret | Value |
| --- | --- |
| `MOBILE_KEYSTORE_BASE64` | Base64 encoding of the release keystore as a single line (command below). |
| `MOBILE_KEYSTORE_PASSWORD` | Password for the release keystore. |
| `MOBILE_KEY_ALIAS` | Alias of the signing key inside the keystore. |
| `MOBILE_KEY_PASSWORD` | Password for the signing key. |

Encode the release keystore as one line:

```bash
base64 < mobile-release.jks | tr -d '\n'
```

For local signed builds, Gradle reads all four signing values exclusively from environment variables;
`mobile/local.properties` is not used for signing. Set `MOBILE_KEYSTORE_FILE` to the keystore path and
export `MOBILE_KEYSTORE_PASSWORD`, `MOBILE_KEY_ALIAS`, and `MOBILE_KEY_PASSWORD`. If any of the four is
missing or blank, the release build is unsigned.

## Last.fm

Used by **Android Build** and **Android Release**. When empty, the app is compiled with blank Last.fm
credentials and Last.fm sign-in and scrobbling cannot be used.

| Secret | Value |
| --- | --- |
| `LASTFM_API_KEY` | Last.fm API key for the Sistrum application. |
| `LASTFM_API_SECRET` | Matching Last.fm API shared secret. |

Local builds can set the same names in `mobile/local.properties` or the environment.

## Release changelog

Used by **Publish Changelog**, which **Android Release** calls after publishing a release.

| Secret | Value |
| --- | --- |
| `RELEASE_APP_ID` | GitHub App ID for a GitHub App installed on this repository with **Contents: Read and write** permission. |
| `RELEASE_APP_PRIVATE_KEY` | PEM private key generated for that GitHub App. |

The App token commits `mobile/CHANGELOG.md` updates directly to `main` and updates release notes.
Using a GitHub App token lets those commits trigger the normal `main` workflows, unlike commits made
with the built-in `GITHUB_TOKEN`.

## Built-in token

`GITHUB_TOKEN` is provided automatically by GitHub Actions and needs no repository secret. Workflow
permissions allow **Android Tag** to commit the version bump and tag, **Android Release** to publish
the APK and update `releases/latest-release.json`, and the other workflows to read the repository.
If branch protection is added to `main`, allow the release App and GitHub Actions to write to it, or
adjust the protection rules for these release commits.
