# Security Policy

## Supported versions

| Version | Supported |
|---|---|
| 1.0.x (current) | yes |
| < 1.0.0 | no |

Security fixes are made against the latest release on `main` first and backported at maintainer discretion.

## Reporting a vulnerability

Please report vulnerabilities **privately** — never open a public issue, pull request, or discussion with exploit details.

1. Preferred: use GitHub's **private vulnerability reporting** for this repository (the *Security* tab → *Report a vulnerability*).
2. If private reporting is unavailable, contact the maintainer through the GitHub profile linked from the repository without posting sensitive details publicly.

Include, as far as possible:

- Affected component (Android app, backend API, Docker/Compose configuration, database schema, …)
- Description and impact of the issue
- Steps to reproduce (with your own test accounts/data only)
- Suggested mitigation, if you have one

Never access, modify, or exfiltrate other users' data, and do not test against production systems or accounts you do not own. Good-faith research conducted under these rules is welcome and will not be treated as hostile.

## What to expect

- Acknowledgement of your report within **3 business days**.
- An assessment of severity and scope, followed by a fix or a mitigation plan.
- A coordinated disclosure once a fix is available; reporters are credited in the advisory/release notes unless they prefer to remain anonymous.

## Scope highlights

Particularly sensitive areas include authentication and token handling (JWT/refresh rotation, Android secure storage), password reset and email verification, media upload and URL signing, payment webhooks, rate limiting, and anything that could expose credentials or other users' private media/messages.

Leaked secrets are in scope as well: private keys, keystores, service-account files, and production credentials must never be committed (the repository templates list variable **names only**). Report any suspected leak privately so it can be rotated.

Out of scope: issues in third-party providers themselves, social engineering, physical attacks, and vulnerabilities in forks or deployments that diverge from this repository.
