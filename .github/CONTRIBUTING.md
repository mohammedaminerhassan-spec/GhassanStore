# Contributing to GhassanStore

Thank you for considering a contribution. This document describes how to work on the project: an Android Jetpack Compose client (`app/`) and a Rust/Actix Web API with PostgreSQL + Redis (`backend/`). By participating you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Ways to contribute

- **Bugs and regressions** — open an issue with the bug-report template (steps to reproduce, expected vs. actual behavior, device/OS or backend environment, relevant logs without secrets).
- **Features** — open an issue first for anything beyond a small fix, so scope and design can be agreed before code is written.
- **Documentation** — README, migration notes, comments, and translations are all welcome. Localization lives in code (`core/localization/`, four languages: Arabic, Amazigh, English, French).
- **Security issues** — never in a public issue or pull request. Follow [SECURITY.md](SECURITY.md).

## Repository layout

| Path | Contents |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose, Room, Hilt) |
| `backend/` | Rust/Actix Web API (`src/`), PostgreSQL migrations (`migrations/`), Docker Compose deployment |
| `gradle/libs.versions.toml` | Single source of truth for Android dependency and plugin versions |
| `.github/` | Community files, issue/PR templates, Dependabot |

## Setting up

**Android**

- JDK 21 (Gradle daemon toolchain) and Android SDK platform 36.
- Run the unit tests and lint before submitting:

  ```bash
  ./gradlew :app:testDebugUnitTest
  ./gradlew :app:lint
  ```

  Screenshot tests use Roborazzi; update golden images deliberately and call out changes in the pull request.

**Backend**

- Rust stable (edition 2021) and `cargo`. Dependencies are pinned in `backend/Cargo.toml` / `Cargo.lock`; `backend/Dockerfile` shows the release build (Debian slim, non-root).
- Verify `cargo check`, the Docker image build, and `/api/v1/health/live` before submitting backend changes.

**Configuration** — copy `backend/.env.example` to `backend/.env` and fill in your own values for local runs. Never commit real credentials, tokens, keystores, or service-account files.

## Code conventions

- **Kotlin:** official code style (`kotlin.code.style=official`), structured concurrency (no `GlobalScope`), DTOs kept separate from domain models, Compose state hoisted to ViewModels.
- **Rust:** keep `cargo check` warning-free; handlers stay thin and async — never block the Actix runtime; validate JSON and ownership at the boundary; use `ApiError` tokens for client responses.
- **SQL:** migrations in `backend/migrations/` are append-only and numbered — never edit an applied migration (sqlx enforces checksums), add the next number. Pick server-side `numeric` types for money, not floats.
- **Room:** schema changes need a migration and the exported schema JSON in `app/schemas/` updated.
- Keep diffs focused: one concern per pull request, no unrelated reformatting.

## Commits and pull requests

Use short, imperative commit subjects with a Conventional-Commit style prefix, as in recent history:

```text
fix(android): map nullable message timestamps to non-null
docs: refresh architecture README
chore(dev): import perf-profile.sh
test(android): resolve Robolectric runtime
```

For pull requests:

1. Branch from `main`, keep the change focused, and reference the issue (`Fixes #123`).
2. Fill in the pull-request template (summary, what changed, how it was tested).
3. Make sure the checks above pass for the area you touched (Android tests/lint and/or backend build + health probe).
4. Expect review feedback; maintainers may ask for smaller diffs, tests for new branches, or a changelog entry in `.github/CHANGELOG.md`.

## Releases

Versions are project-wide: Android `VERSION_CODE`/`VERSION_NAME` live in `version.properties`. Document user-visible changes under `[Unreleased]` in the changelog as part of your pull request.
