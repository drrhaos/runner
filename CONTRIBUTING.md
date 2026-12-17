# Contributing to Runner

Thank you for your interest in contributing! This document explains how to set up the project and submit changes.

## Prerequisites

- Android Studio Hedgehog or newer
- JDK 17 (matches CI)
- Android SDK with API 36 and Build Tools 35.0.0
- Git

## Getting started

1. Fork the repository and clone your fork:

```bash
git clone https://github.com/drrhaos/runner.git
cd runner
```

2. Copy the SDK configuration template:

```bash
cp local.properties.example local.properties
```

Edit `local.properties` and set `sdk.dir` to your Android SDK path.

3. Open the project in Android Studio and sync Gradle, or build from the command line:

```bash
./gradlew :app:assembleDebug
```

4. Generate and commit Room schemas (first-time setup after SDK install):

```bash
./gradlew :app:kspDebugKotlin
git add app/schemas/
```

Required SDK components (same as CI):

```bash
sdkmanager "platforms;android-36" "build-tools;35.0.0"
```

## Before submitting a pull request

Run these checks locally:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Optional coverage report:

```bash
./gradlew :app:jacocoTestReport
```

Reports are written to `app/build/reports/`.

## Branching and commits

- Create a feature branch from `master`: `git checkout -b feature/my-change`
- Write clear commit messages in English or Russian
- Keep pull requests focused on one topic

## Release signing (maintainers only)

Release builds require a keystore. Copy the template and fill in your values locally (never commit secrets):

```bash
cp keystore.properties.example keystore.properties
```

For CI releases, configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

## Code style

- Follow existing Kotlin and XML conventions in the project
- Prefer string resources over hardcoded UI text
- Match the MVVM structure: UI in fragments, logic in ViewModels, persistence in `data/`

## Translating Runner

English is the base language; every other language is a copy of its strings. No Android Studio or
build is needed — a text editor and a GitHub account are enough.

1. Say in the [translation issue](https://github.com/drrhaos/runner/issues?q=is%3Aissue+is%3Aopen+label%3Atranslation)
   which language you take, so two people don't translate the same one.
2. Copy `app/src/main/res/values/strings.xml` to `app/src/main/res/values-<code>/strings.xml`,
   where `<code>` is the two-letter language code: `values-de`, `values-es`, `values-fr`. For a
   regional variant add `-r` and the region: `values-pt-rBR`.
3. Translate the text between the tags; keep the `name="…"` attributes as they are. Leave out
   (or delete) every string marked `translatable="false"`.
4. Keep the placeholders and markup: `%1$s`, `%d`, `%.1f` stand for values the app fills in,
   `\n` is a line break, `\'` an apostrophe, and `&lt;` `&amp;` stand for `<` and `&`.
5. `<plurals>` hold the forms of a word by count. Give the forms your language uses (`one`,
   `few`, `many`, `other` …); the English file has only `one` and `other`, the Russian one shows
   a language with more.
6. Many strings are spoken during a run by the phone's speech engine (`voice_…`): write them the
   way they should sound, short and plain.
7. Optionally translate `app/src/debug/res/values/strings.xml` the same way (debug builds only).
8. Open a pull request. A partial translation is fine: the strings you leave out show in
   English, and anyone can finish them later.

The new language appears by itself in Settings → Language and, on Android 13 and newer, in the
system's per-app language settings — no code changes are needed. To check your file builds, run
`./gradlew :app:lintDebug` or just let CI do it on the pull request.

To fix a string in an existing translation, edit it in that language's `values-<code>/strings.xml`
and open a pull request, or tell us in an issue.

## Reporting issues

Use GitHub Issues for bugs and feature requests. Include Android version, device model, and steps to reproduce when reporting bugs.

## Questions

Open a GitHub Issue or Discussion if something in this guide is unclear.
