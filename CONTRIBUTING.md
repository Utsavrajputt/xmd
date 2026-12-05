# Contributing to Xmd

Thanks for helping! Please read the [Code of Conduct](CODE_OF_CONDUCT.md) first.

## Before you start

- Search [existing issues](https://github.com/Utsavrajputt/xmd/issues) and the [CHANGELOG](CHANGELOG.md).
- For big changes, open an issue to discuss the idea first.
- Security problems: see [SECURITY.md](SECURITY.md), not a public issue.

## Reporting bugs / requesting features

Use the issue templates. Include app version, flavor, device, Android version, exact steps and expected vs actual result. Never post cookies, tokens or private links.

## Development

1. Fork and branch from `main`: `git checkout -b feat/short-name`.
2. Build: `./gradlew assembleDebug` (JDK 17, Android SDK; CI also builds every push).
3. Stack: Kotlin, Jetpack Compose + Material 3, Room, OkHttp, yt-dlp.
4. Keep changes focused; follow `.editorconfig`.
5. UI text goes in `res/values/strings*.xml` (never hard-coded). Translations live in `values-xx/strings_l10n.xml`.
6. Update `CHANGELOG.md` for user-visible changes.

## Pull requests

- One topic per PR, with a clear description and the checks you actually ran.
- Add screenshots for UI changes.
- Don't commit secrets, keystores or generated build output.
- Preserve license notices — Xmd is **AGPL-3.0-or-later**; contributions are licensed the same way.

## Commit style

Short imperative subject, e.g. `fix: cancel all now covers queued items`.
