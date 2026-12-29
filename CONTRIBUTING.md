# Contributing to RuvaMusic

Thanks for your interest. RuvaMusic is a personal project by Belal; bug
reports and small, focused fixes are welcome.

## Reporting bugs

Use the bug report template and include your Android version, device,
app version (Settings → About) and steps to reproduce. A screenshot of
Settings → Diagnostics helps for playback problems.

## Building

See "Build from source" in the [README](README.md). There is no Gradle
and there are no external libraries or crates: a Rust core
(`rust/`) plus a native Java Android shell (`app/`), built by
`build.sh`.

Before sending a change:

- `cargo test` in `rust/` must pass (build.sh runs it too).
- Keep the no-external-dependencies rule: no new crates, libraries or
  SDKs without discussing it in an issue first.
- Keep both languages working: user-facing strings go through `L10n`
  in English and Arabic, with RTL layout intact.
- Do not commit signing keys, keystores, passwords, APKs or generated
  assets — see `.gitignore`.

## Scope

RuvaMusic plays music already on the device. It does not stream,
download or host music, and features that would require accounts,
tracking or third-party catalogs are out of scope.

By contributing, you agree your contribution is licensed under the
project's [MIT license](LICENSE).
