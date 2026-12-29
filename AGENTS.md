# Notes for agents

## Releasing a new version

When you release a new version of Dusk, push it to GitHub automatically, without asking first, then notify the user that you just did.

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Run the tests and build the release APK (see the README).
3. Commit and push to `main`.
4. Check that the push arrived, then tell the user the version and what changed. If it failed, say so.

Never commit `dusk.jks`, `keystore.properties` or APK files. Every release must be signed with the same `dusk.jks`, or it won't install over the existing app.
