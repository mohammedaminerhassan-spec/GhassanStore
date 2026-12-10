## Summary

<!-- What changed and why. Link the issue: Fixes #123 -->

## Type of change

- [ ] Bug fix
- [ ] New feature
- [ ] Refactor / cleanup (no behavior change)
- [ ] Documentation
- [ ] Build / infrastructure / tooling

## Areas touched

- [ ] Android app (`app/`)
- [ ] Backend (`backend/src/`)
- [ ] Database schema or migrations (`backend/database/`)
- [ ] Infrastructure (Docker, NGINX, Compose, scripts)
- [ ] Documentation or community files

## Testing performed

<!--
Describe exactly what you ran, e.g.:
- ./gradlew :app:testDebugUnitTest — pass
- ./gradlew :app:lint — pass
- Backend image builds; GET /api/v1/health/live — pass
Remove lines that do not apply. If something could not be run, say why.
-->

## Screenshots (UI changes only)

<!-- Before/after screenshots or recordings, with test data only. -->

## Checklist

- [ ] Commits follow the prefixes in [CONTRIBUTING.md](CONTRIBUTING.md) (e.g. `fix(android): …`)
- [ ] No secrets, tokens, keystores, or service-account files included
- [ ] New behavior has test coverage, or the PR explains why not
- [ ] Schema changes are append-only migrations; Room exports updated if applicable
- [ ] User-visible changes noted in `.github/CHANGELOG.md` under `[Unreleased]`
