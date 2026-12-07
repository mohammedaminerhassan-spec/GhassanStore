# Contributing to GhassanStore

Thank you for considering a contribution. This document describes how to work on the project; the [README](../README.md) describes what the project is and how its components fit together. By participating you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Ways to contribute

- **Bugs and regressions** — open an issue with the bug-report template (steps to reproduce, expected vs. actual behavior, device/OS or backend environment, relevant logs without secrets).
- **Features** — open an issue first for anything beyond a small fix, so scope and design can be agreed before code is written.
- **Documentation** — README, migration notes, comments, and translations are all welcome. Localization lives in code (`core/localization/`, four languages: Arabic, Amazigh, English, French).
- **Security issues** — never in a public issue or pull request. Follow [SECURITY.md](SECURITY.md).

## Repository layout

| Path | Contents |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose, Room, Hilt) |
| `backend/` | C++20/Drogon service, PostgreSQL schema + migrations, Docker/NGINX deployment |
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

- CMake ≥ 3.18 and a C++20 compiler. Native dependencies (Drogon, JsonCpp, libcurl, OpenSSL, fmt, simdjson, optionally Argon2, hiredis/redis-plus-plus, xxHash, mimalloc) are declared in `backend/CMakeLists.txt`; the `backend/Dockerfile` shows the reference build (Ubuntu 24.04, multi-arch).
- The backend unit-test target is opt-in (`GS_BUILD_TESTS`); `ASAN`/`UBSAN` build types are defined for sanitizer runs. At minimum, verify the image builds and `/api/v1/health/live` answers before submitting backend changes.

**Configuration** — copy `backend/.env.example` to `backend/.env` and fill in your own values for local runs. Never commit real credentials, tokens, keystores, or service-account files.

## Code conventions

- **Kotlin:** official code style (`kotlin.code.style=official`), structured concurrency (no `GlobalScope`), DTOs kept separate from domain models, Compose state hoisted to ViewModels.
- **C++:** C++20 with `-Wall -Wextra -Wpedantic` clean; controllers stay thin (business logic in `services/`); database and provider access is asynchronous — never block the event loop; validate JSON at the boundary.
- **SQL:** migrations in `backend/database/` are append-only and numbered — never edit an applied migration, add the next number. Pick server-side `numeric` types for money, not floats.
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
