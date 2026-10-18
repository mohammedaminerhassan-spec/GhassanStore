---
name: backend-correctness-security-review
description: Check GhassanStore backend correctness, authorization, moderation, privacy, payments and failure paths before release.
compatibility: opencode
---

# Backend Correctness and Security Review

## Prioritize correctness before speed
- Validate public product/reel reads filter deleted, hidden and pending/rejected content according to business policy; inspect listings, search, detail, recommendations, caches and Nginx cache.
- Enforce server-side object-level authorization for merchant/product/order/chat/media access. Never trust user IDs, merchant IDs or roles supplied by the Android client without checking token/DB ownership.
- Use parameterized SQL; audit dynamic SQL identifiers and authorization conditions.
- Verify JWT expiry/refresh/revocation, Google/Facebook login callbacks, payment/webhook signatures, Agora/FCM secret handling and upload access control.
- Review missing/empty provider keys, timeout/429/5xx paths, circuit breaker, retry safety, rate limits and idempotency.
- Distinguish implemented features from stubs or placeholders. A fake score with HTTP 200 is a correctness defect, not “AI available”.
- Treat provider/image URLs as untrusted. Prevent SSRF, oversized content, path traversal, MIME spoofing, secret leakage and unrestricted uploads.
- Do not claim “secure” or “all services working” unless critical paths and negative cases were exercised.

## GhassanStore specific areas to verify
Product moderation writes pending/hidden when Groq fails but public reads need visibility filters; check workflow for approving pending products. `visionAnalyze` currently identifies itself as `heuristic-stub-v1`; `analyzeImagesCompat` passes the description to Groq rather than image content. Recheck storage URL vs local bytes and Redis health semantics. Do not make the product visible as a shortcut to fix a queue/provider failure.

## Findings format
Severity + confidence; exact file/line; exploit/functional scenario; impact; recommended patch; regression test; migration/rollout notes. Separate verified bug from risk or design question.
