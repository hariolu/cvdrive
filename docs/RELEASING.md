# Releasing CVDrive

CVDrive ships from GitHub Releases, as CVapp does, and the app looks for updates in the same place. A release is
one thing: **a signed APK attached to a GitHub release whose tag matches `versionName`.** The `Release` workflow makes it.

```bash
# 1. In app/build.gradle: versionCode up by one, versionName to the new version. Commit.
# 2. An annotated tag. Its message is what drivers read in the update window.
git tag -a v0.6 -m "What is new, in plain words."
# 3. Push both.
git push origin main
git push origin v0.6
```

The workflow runs the tests and lint, builds, signs, checks the signer and publishes, in a few minutes:

```bash
gh run watch
gh release view v0.6
```

## Two mistakes that break updates

The workflow refuses both.

- **`versionCode` must grow.** Android refuses an APK whose code is not higher than the installed one's, so the app
  would download the update and the install would fail.
- **The tag must match `versionName`.** The updater compares the tag with the installed app's `versionName`. If they
  differ, the same update is offered for ever.

A tag without a message (a lightweight one) gets GitHub's generated notes, never the commit message.

## The key

The same key as CVapp's, certificate SHA-256 `64dbcbcd5c239cb5eaa1d4a0c7a1b755b04841927b687feb2f71dce65fd58193`.
Android accepts an update only from the key that signed the installed app, so a lost key means no installed copy can be
updated again. It never enters this repository:

- local builds read it through `keystore.properties` (gitignored);
- the workflow reads the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`, and compares the
  signer with the variable `SIGNING_CERT_SHA256`.

## How the app finds an update

`update/Updater.kt` asks `releases/latest` (drafts and prereleases are skipped), takes the first `.apk` and compares
versions by numbers, so 0.10 comes after 0.9.

- On launch at most every 6 hours; Settings → Updates → Check for updates at any time.
- A release found and not installed is written down and offered again on every launch, without asking GitHub.
- The first update on a phone needs "install unknown apps". The app opens the right page, and the download goes on when
  the driver comes back.
- **Nothing is offered or installed while a trip is open.** The install replaces the running app and would cut the trip.
- If the old version held the dongle, the new one takes it again (`update/Updated.kt`).

To try the updater before a release, build it against a repository that has one:
`./gradlew assembleDebug -PupdateRepo=hariolu/cvapp`. It goes as far as Android's installer.

## When something goes wrong

- **A broken build is out:** `gh release delete v0.6 --yes`; the updater falls back to the one before. Then ship a higher
  version, since phones that took it only go up.
- **The workflow refused the tag:** fix `app/build.gradle`, delete the tag here and on GitHub, tag again.
